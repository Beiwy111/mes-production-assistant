"""Windows acceptance for the posted warehouse ledger on the existing P2 primary/replica pair."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from importlib import import_module
import json
import os
from pathlib import Path
import re
from threading import Barrier
import time
import uuid

import pymysql
import requests
from playwright.sync_api import expect, sync_playwright

# Use the same guarded instances, test accounts, lot setup and restart procedure as the quality audit.
training = import_module("quality-history-routing-audit")
LEDGER = "/warehouse/transactions/list"
REC = "/warehouse/reconciliation"
WH = training.WH
STAGE = Path(r"D:\mes-training-p1\quality-history-20261206-195206795")
ORIGINAL = ("ITQI70", "ITQI71", "ITQI73")


def read_json(file):
    return json.loads(file.read_text(encoding="utf-8-sig"))


def logged_call(primary, nodes, call):
    start = primary.value("SELECT NOW(6)")
    value = call()
    end = primary.value("SELECT NOW(6)")
    traces = {
        node.id: [(row["tid"], " ".join(row["argument"].lower().split()))
                  for row in node.trace(start, end) if row["sid"] == node.id]
        for node in nodes
    }
    return value, traces


def primary_call(api_path, primary, replica, patterns, call, evidence):
    nodes = [primary, replica] if replica else [primary]
    result, traces = logged_call(primary, nodes, call)
    threads = {}
    for name, pattern in patterns.items():
        threads[name] = sorted({tid for tid, sql in traces[101] if re.search(pattern, sql)})
        assert threads[name], (api_path, name, "missing primary SQL")
        assert not any(re.search(pattern, sql) for _, sql in traces.get(102, ())), (api_path, name, "replica SQL")
    evidence.append(dict(at=training.now(), path=api_path, serverId=101, threadIds=threads,
                         replicaOnline=bool(replica)))
    return result


def api_ledger(api, primary, replica, expected, force=False):
    nodes = [primary, replica] if replica else [primary]
    (rows, server), traces = logged_call(
        primary, nodes, lambda: api.request(LEDGER, user=WH, primary=force))
    assert server in (101, 102) and (expected is None or server == expected), (server, expected)
    ledger_sql = "from inventory_transaction t"
    ledger_threads = {tid for tid, sql in traces[server] if ledger_sql in sql}
    probes = {tid for tid, sql in traces[server] if sql == "select @@server_id"}
    assert len(probes) == 1 and probes == ledger_threads, (probes, ledger_threads)
    thread = probes.pop()
    statements = [sql for tid, sql in traces[server] if tid == thread]
    labels = [sql for sql in statements if "from warehouse_location_slot s" in sql]
    assert labels and all("z.zone_name" in sql and "s.row_no" in sql for sql in labels)
    assert not any(re.search(r"\bs\.(occupied|capacity|inventory_id|material_id)\b", sql) for sql in labels)
    assert not any(re.search(r"\b(from|join) inventory\b", sql) for sql in statements)
    assert not any(re.match(r"^(insert|update|delete|replace|create|alter|drop)\b", sql)
                   or "for update" in sql for sql in statements)
    assert not any(ledger_sql in sql for _, sql in traces.get(101 if server == 102 else 102, ()))
    return rows, dict(serverId=server, threadId=thread, slotReads=len(labels), onlySlotLabelFields=True, rows=len(rows),
                      sha256=training.digest(rows), forcedPrimary=force)


def source_entry(db, number):
    return db.one("""SELECT t.transaction_no id, t.batch_no batch, t.location_code slot, t.quantity qty,
        t.warehouse_code warehouse, t.material_id material, w.work_order_no workOrder, q.inspection_no inspection
        FROM inventory_transaction t JOIN work_order w ON w.work_order_id=t.related_work_order_id
        JOIN quality_inspection q ON t.transaction_no=CONCAT('ITQI',q.inspection_id)
        WHERE t.transaction_no=%s AND t.transaction_type='PRODUCT_IN'""", number)


def sample_fields(row):
    return dict(batch=row["batchNo"], slot=row["locationCode"], qty=row["quantity"])


class LedgerPage:
    def __init__(self, browser, api):
        self.context = browser.new_context(viewport={"width": 1600, "height": 1000})
        self.context.route("https://fonts.googleapis.com/**", lambda route: route.abort())
        profile = dict(api.data("/auth/userInfo", user=WH), roleKey="warehouse")
        self.context.add_init_script("sessionStorage.setItem('token'," + json.dumps(api.tokens[WH])
                                    + ");sessionStorage.setItem('userInfo'," + json.dumps(json.dumps(profile)) + ");")
        self.page = self.context.new_page()
        self.page.set_default_timeout(15000)
        self.pane = self.page.locator("#pane-flow")
        self.search = self.pane.get_by_placeholder("物料编码 / 名称 / 单据")
        self.page.goto(training.BASE + "/warehouse/capacity?tab=flow", wait_until="domcontentloaded")
        self.search.wait_for()

    def refresh(self, server, rows, samples):
        with self.page.expect_response(lambda resp: resp.url.endswith("/api" + LEDGER)) as response:
            self.pane.get_by_role("button", name="刷新").click()
        result = response.value
        assert result.json()["data"] == rows
        assert result.headers.get("x-mes-db-server-id") == str(server)
        assert "no-store" in result.headers.get("cache-control", "")
        rendered = {}
        for number, expected in samples.items():
            self.search.fill(number)
            lines = self.pane.locator(".el-table__body-wrapper tbody tr")
            if expected is None:
                expect(lines).to_have_count(0)
                rendered[number] = None
                continue
            expect(lines).to_have_count(1)
            line = lines.filter(has_text=expected["batch"])
            expect(line).to_be_visible()
            cells = line.locator("td").all_text_contents()
            assert float(cells[4]) == float(expected["qty"]) and expected["slot"] in cells[6]
            assert cells[7].strip() == expected["batch"], (number, cells)
            rendered[number] = dict(batch=cells[7], slotLabel=cells[6], quantity=cells[4])
        return dict(url=self.page.url, serverId=server, rendered=rendered)


def check_phase(label, api, primary, replica, server, baseline, samples, page, evidence):
    before = training.readonly_proof(primary)
    rows, auto = api_ledger(api, primary, replica, server)
    reference, forced = api_ledger(api, primary, replica, 101, force=True)
    assert rows == reference
    indexed = {r["id"]: r for r in rows}
    assert len(indexed) == len(rows)
    assert all(indexed.get(r["id"]) == r for r in baseline["rows"]), "changed previous ledger rows"
    assert training.readonly_proof(primary) == before, "read modified the primary"
    facts = {}
    for number, wanted in samples.items():
        if wanted is None:
            assert number not in indexed
            continue
        original = source_entry(primary, number)
        assert sample_fields(indexed[number]) == {k: original[k] for k in ("batch", "slot", "qty")} == wanted
        facts[number] = original
    browser = page.refresh(server, rows, samples)
    evidence.append(dict(stage=label, at=training.now(), automatic=auto, forced=forced,
                         sources=facts, browser=browser, stablePrimaryFingerprint=before))
    print(label, "server", server, "thread", auto["threadId"], "rows", len(rows), flush=True)


def observe_recovery(api, primary, replica, expected_digest, evidence):
    # Hikari can still be replacing sockets from the stopped instance after GTID catch-up.
    start = time.monotonic()
    while time.monotonic() - start < 25:
        _, receipt = api_ledger(api, primary, replica, expected=None)
        assert receipt["sha256"] == expected_digest, "changed report during reconnection"
        evidence.append(dict(receipt, at=training.now(), elapsedMs=round((time.monotonic() - start) * 1000)))
        if receipt["serverId"] == 102:
            return
        time.sleep(0.25)
    raise AssertionError("ledger still on the primary 25 seconds after GTID catch-up")


def live_stock(api, primary, replica, number, evidence):
    source = source_entry(primary, number)
    scope = dict(materialId=source["material"], warehouseCode=source["warehouse"],
                 locationCode=source["slot"], batchNo=source["batch"])
    def read(path, body, patterns):
        return primary_call(path, primary, replica, patterns,
                            lambda: api.data(path, body, WH), evidence)
    catalog = read("/warehouse/inventory/catalog", None, {"catalog": r"select m\.material_id as materialid"})
    assert any(r["materialId"] == source["material"] for r in catalog)
    stock = read("/warehouse/inventory/list", None, {"inventory": r"from inventory i\b"})
    matching = [r for r in stock if r.get("batchNo") == scope["batchNo"] and r.get("locationCode") == scope["locationCode"]]
    assert len(matching) == 1 and matching[0]["quantityOnHand"] == source["qty"]
    summary = read(REC + "/list", dict(scope, page=1), {"reconciliation": r"with book as"})
    detail = read(REC + "/detail", dict(scope=scope, page=1),
                  {"ledger": r"from mes_wh_ledger", "physicalCounts": r"from mes_wh_physical_count"})
    assert summary["total"] == 1 and detail["total"] == 1
    assert summary["rows"][0]["bookQuantity"] == detail["row"]["bookQuantity"] == detail["row"]["expected"] == source["qty"]
    assert detail["flows"][0]["transactionNo"] == number
    return scope, detail["version"]


def prepare(api, primary, evidence):
    control = training.prepare_control(api, primary, "LED" + uuid.uuid4().hex[:9].upper())
    _, audit = training.prove_primary_write(api, primary, "质检放行",
        lambda: api.data("/quality/inspection/pass", dict(inspectionId=control["id"], sampleQuantity=2,
                        qualifiedQuantity=2, unqualifiedQuantity=0, remark="独立仓储流水验收")),
        {"inspection": r"^\s*UPDATE\s+quality_inspection\s+SET", "round": r"^\s*INSERT\s+INTO\s+quality_inspection_round"})
    evidence.append(audit)
    tasks = json.loads(primary.value("SELECT state_json FROM mes_core_runtime_state WHERE state_key='core'"))["inboundTasks"]
    task, = [t for t in tasks if t["refNo"] == control["no"] and t["status"] == "待入库"]
    assert task["quantity"] == 6 and task["batchNo"] == control["batch"]
    return dict(control, receipt="ITQI" + str(control["id"]), task=task["id"])


def balances(db, case):
    return db.one("""SELECT
        (SELECT COUNT(*) FROM inventory_transaction WHERE transaction_no=%s OR
            (transaction_type='PRODUCT_IN' AND (related_work_order_id=%s OR batch_no=%s))) postings,
        (SELECT COALESCE(SUM(quantity),0) FROM inventory_transaction
            WHERE related_work_order_id=%s AND transaction_type='PRODUCT_IN') posted,
        (SELECT COUNT(*) FROM inventory WHERE batch_no=%s) inventoryRows,
        (SELECT COALESCE(SUM(quantity_on_hand),0) FROM inventory WHERE batch_no=%s) book""",
        case["receipt"], case["workId"], case["batch"], case["workId"], case["batch"], case["batch"])


def submit(api, payload):
    with requests.Session() as session:
        session.trust_env = False
        response = session.post(training.BASE + "/api/mes/action", json=dict(action="confirmInbound", payload=payload),
                                headers={"Authorization": "Bearer " + api.tokens[WH]}, timeout=18)
        packet = response.json()
        return dict(code=packet["code"], message=packet.get("message"))


def post_once(api, primary, replica, case, concurrent, evidence):
    review = primary_call(REC + "/inbound-review", primary, replica, {"sourceInspection": r"from quality_inspection\b"},
                          lambda: api.data(REC + "/inbound-review", {"taskId": case["task"]}, WH), evidence)
    assert review["allowed"] and review["released"] == 6 and review["inspectionNo"] == case["no"]
    slot = api.data("/warehouse/slots/available?category=FINISHED", user=WH)[0]["slotCode"]
    payload = dict(taskId=case["task"], slotCode=slot, reviewVersion=review["version"])
    before = balances(primary, case)
    assert all(v == 0 for v in before.values())
    def confirmations():
        if not concurrent:
            return [submit(api, payload)]
        barrier = Barrier(2, timeout=12)
        def click(_):
            barrier.wait()
            return submit(api, payload)
        with ThreadPoolExecutor(max_workers=2) as workers:
            return list(workers.map(click, range(2)))
    replies = primary_call("/mes/action confirmInbound", primary, replica, {
        "inventory": r"^(update inventory set|insert into inventory\s*\()",
        "ledger": r"^insert into inventory_transaction\s*\("}, confirmations, evidence)
    assert sorted(r["code"] for r in replies) == ([200, 409] if concurrent else [200]), replies
    repeated = submit(api, payload)
    assert repeated["code"] == 409, repeated
    after = balances(primary, case)
    assert after == dict(postings=1, posted=6, inventoryRows=1, book=6), after
    case.update(slot=slot, confirmReplies=replies, repeated=repeated, before=before, after=after)
    return dict(batch=case["batch"], slot=slot, qty=6)


def run(stage, baseline, out):
    assert stage == STAGE and baseline["originalServer"] == 101 and set(baseline["expected"]) == set(ORIGINAL)
    cfg = read_json(stage / "private.json")
    assert [cfg[k] for k in ("primaryPort","replicaPort","httpPort","uiPort","redisPort","database")] == [
        23806, 23807, 28888, 28890, 26880, "mes_training"]
    primary, replica = (training.Node(stage, cfg, r) for r in (False, True))
    assert [primary.guard(), replica.guard()] == baseline["instances"]
    channel = replica.one("SHOW REPLICA STATUS")
    assert channel["Source_Host"] == "127.0.0.1" and (channel["Source_Port"], channel["Source_Server_Id"], channel["Auto_Position"]) == (23806,101,1)
    assert replica.value("SELECT @@super_read_only") == 1
    out["initialGTID"] = training.caught_up(primary, replica)
    api = training.Api()
    for user in (WH, training.QC, training.OP):
        api.login(user)
    logs = [(n, n.one("SELECT @@global.general_log enabled,@@global.log_output dest")) for n in (primary, replica)]
    restore_replica = False
    samples = dict(baseline["expected"])
    try:
        for node, _ in logs:
            training.log_on(node)
        baseline_rows, first = api_ledger(api, primary, replica, 102)
        assert all(v in baseline_rows for v in baseline["rows"])
        out["beforeControls"] = first
        with sync_playwright() as pw:
            browser = pw.chromium.launch(executable_path=os.environ["MES_TEST_CHROMIUM"], headless=True)
            try:
                page = LedgerPage(browser, api)
                lag = prepare(api, primary, out["primaryOperations"])
                outage = prepare(api, primary, out["primaryOperations"])
                out["controls"] = dict(lag=lag, outage=outage)
                for case in (lag, outage):
                    samples[case["receipt"]] = None
                training.caught_up(primary, replica)
                check_phase("健康", api, primary, replica, 102, baseline, samples, page, out["phases"])
                live_stock(api, primary, replica, "ITQI73", out["primaryOperations"])

                restore_replica = True
                replica.execute("STOP REPLICA SQL_THREAD")
                samples[lag["receipt"]] = post_once(api, primary, replica, lag, False, out["primaryOperations"])
                applied = replica.value("SELECT GTID_SUBSET(%s,@@GLOBAL.gtid_executed)", primary.value("SELECT @@GLOBAL.gtid_executed"))
                status = replica.one("SHOW REPLICA STATUS")
                behind = balances(replica, lag)
                assert applied == 0 and (status["Replica_IO_Running"], status["Replica_SQL_Running"]) == ("Yes","No")
                assert behind == dict(postings=0, posted=0, inventoryRows=0, book=0)
                out["lag"] = dict(gtidSubset=applied, io="Yes", sqlThread="No", replica=behind, primary=lag["after"])
                check_phase("复制延迟", api, primary, replica, 101, baseline, samples, page, out["phases"])
                live_stock(api, primary, replica, lag["receipt"], out["primaryOperations"])

                # Shut down the same still-lagging replica; recovery must replay both postings.
                replica.guard()
                try:
                    replica.execute("SHUTDOWN")
                except pymysql.OperationalError as error:
                    if error.args[0] not in (2006, 2013):
                        raise
                training.wait_for(lambda: not training.has_listener(23807), 15, "replica shutdown")
                out["outage"] = dict(replicaPort=23807, listening=False)
                samples[outage["receipt"]] = post_once(api, primary, None, outage, True, out["primaryOperations"])
                check_phase("从库停机", api, primary, None, 101, baseline, samples, page, out["phases"])
                live_stock(api, primary, None, outage["receipt"], out["primaryOperations"])

                training.restart_replica(stage, replica)
                out["finalGTID"] = training.caught_up(primary, replica)
                assert replica.guard() == baseline["instances"][1] and replica.value("SELECT @@super_read_only") == 1
                restore_replica = False
                training.log_on(replica)
                out["recoveryReads"] = []
                observe_recovery(api, primary, replica, out["phases"][-1]["automatic"]["sha256"], out["recoveryReads"])
                check_phase("恢复追平", api, primary, replica, 102, baseline, samples, page, out["phases"])
                scope, version = live_stock(api, primary, replica, outage["receipt"], out["primaryOperations"])
                observation = dict(scope=scope, version=version, quantity=6, reason="MATCH",
                                   note="独立流水验收", transactionNo=outage["receipt"], requestId=str(uuid.uuid4()))
                count = primary_call(REC + "/count", primary, replica,
                    {"count": r"^insert into mes_wh_physical_count", "stockLock": r"from inventory .*for update"},
                    lambda: api.data(REC + "/count", observation, WH), out["primaryOperations"])
                assert count["difference"] == 0 and count["replayed"] is False
                out["gtidAfterCount"] = training.caught_up(primary, replica)
                count_sql = "SELECT book_quantity book,physical_quantity physical FROM mes_wh_physical_count WHERE count_id=%s"
                assert primary.one(count_sql, count["countId"]) == replica.one(count_sql, count["countId"]) == dict(book=6, physical=6)
                out["physicalCount"] = dict(count, receipt=outage["receipt"], book=6, physical=6)
                for case in (lag, outage):
                    case["recovered"] = balances(replica, case)
                    assert case["recovered"] == balances(primary, case) == case["after"]
                out["replicationRestored"] = True
            finally:
                browser.close()
    finally:
        if restore_replica:
            training.restart_replica(stage, replica)
            training.caught_up(primary, replica)
        for node, previous in logs:
            node.execute("SET GLOBAL general_log=%s", int(previous["enabled"]))
            node.execute("SET GLOBAL log_output=%s", previous["dest"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stage", type=Path, required=True)
    parser.add_argument("--baseline", type=Path, required=True, help="Original page/API receipt from this stage")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    report = dict(started=training.now(), passed=False, phases=[], primaryOperations=[])
    try:
        run(args.stage.resolve(), read_json(args.baseline), report)
        report["passed"] = True
    except Exception as failure:
        report["error"] = str(failure)[:450]
        raise
    finally:
        report["finished"] = training.now()
        args.output.write_text(json.dumps(report, ensure_ascii=False, default=str, indent=2), encoding="utf8")
