"""Real Windows acceptance. Writes are confined to new sibling work orders in the verified P2 database."""
import argparse
from datetime import timedelta
from importlib import import_module
import hashlib
import json
import os
from pathlib import Path
import subprocess
import time
import uuid

import pika
import requests
from neo4j import GraphDatabase
from playwright.sync_api import sync_playwright, expect

previous = import_module("quality-history-routing-audit")
oracle = import_module("graph-sync-source-audit")
projection = import_module("graph-sync")
STAGE = Path(r"D:\mes-training-p1\quality-history-20261206-195206795")
previous.BASE = "http://127.0.0.1:28990"
MANAGER = "li_manager"


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def wait(test, seconds=35):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        result = test()
        if result:
            return result
        time.sleep(.3)
    raise AssertionError("timed out: " + test.__name__)


class Audit:
    def __init__(self, run):
        assert run.parent == STAGE and run.name.startswith("graph-sync-")
        self.run = run
        self.secrets = read(run / "graph-private.json")
        config = read(STAGE / "private.json")
        self.db = previous.Node(STAGE, config, False)
        self.db.guard()
        self.api = previous.Api()
        for user in (MANAGER, previous.QC, previous.WH, previous.OP):
            self.api.login(user)
        marker = self.api.data("/training/graph/samples", user=MANAGER)
        assert {v["orderId"] for v in marker} == {172,173}
        assert {"WO202612001","WO202612002"} <= {v["workOrderNo"] for v in marker}
        self.client = requests.Session()
        self.client.trust_env = False
        self.driver = GraphDatabase.driver("bolt://127.0.0.1:28687", auth=("neo4j",self.secrets["neo"]),
                                           connection_timeout=2, max_transaction_retry_time=0)

    def graph(self, order):
        return self.client.get(previous.BASE + "/api/training/graph/" + str(order), timeout=12,
            headers={"Authorization":"Bearer " + self.api.tokens[MANAGER]}).json()

    def verified(self, order):
        def current():
            result = self.graph(order)
            if result["code"] in (409,503):
                return None
            assert result["code"] == 200, result.get("message")
            return result["data"]
        graph = wait(current, 55)
        with self.driver.session(database="neo4j") as session:
            return oracle.verify(self.db, session, order, graph)

    def releases(self):
        with self.driver.session(database="neo4j") as session:
            return {z["o"]:z["count"] for z in session.run("MATCH (g:GraphRelease {domain:'business_reference'}) "
                "RETURN g.scope_order_id AS o, count(g) AS count")}

    def web(self, name, offline=False):
        profile = dict(self.api.data("/auth/userInfo", user=MANAGER), roleKey="manager")
        with sync_playwright() as pw:
            browser = pw.chromium.launch(executable_path=os.environ["MES_TEST_CHROMIUM"], headless=True)
            try:
                ctx = browser.new_context(viewport={"width":1500,"height":950})
                ctx.route("https://fonts.googleapis.com/**",lambda r:r.abort())
                ctx.add_init_script("sessionStorage.setItem('token',"+json.dumps(self.api.tokens[MANAGER])+
                    ");sessionStorage.setItem('userInfo',"+json.dumps(json.dumps(profile))+");")
                pg = ctx.new_page()
                pg.set_default_timeout(18000)
                pg.goto(previous.BASE + "/production/work-order",wait_until="domcontentloaded")
                pg.get_by_role("button",name="关系追溯").click()
                if offline:
                    expect(pg.get_by_text("图谱暂不可用，生产业务可继续使用",exact=True)).to_be_visible()
                    assert not pg.get_by_test_id("graph-verification").is_visible()
                    return {"unavailableShown":True}
                expect(pg.get_by_test_id("graph-verification")).to_be_visible()
                found = {}
                for number, order in [("WO202612001",172),("WO202612002",173)]:
                    dialog = pg.get_by_role("dialog")
                    dialog.locator(".el-select__wrapper").click()
                    pg.get_by_role("option").filter(has_text=number).click()
                    ref = self.graph(order)["data"]
                    expect(pg.get_by_test_id("graph-verification")).to_contain_text(f"{ref['nodeCount']} 个节点")
                    expect(pg.locator(".graph-caption")).to_contain_text("业务提交后自动同步")
                    expect(pg.locator('[data-layout-settled="true"]')).to_be_visible(timeout=30000)
                    found[number] = pg.get_by_test_id("graph-verification").inner_text()
                pg.locator("summary").filter(has_text="来源核对明细").click()
                pg.get_by_role("button",name="查看来源：").first.click()
                expect(pg.get_by_test_id("graph-provenance")).to_contain_text("customer_order")
                pg.screenshot(path=str(self.run/(name+"-page.png")))
                return found
            finally:
                browser.close()

    def scope(self, kind, ref):
        url="http://127.0.0.1:28988/ai-internal/training-graph/targets"
        answer=self.client.post(url,headers={"Authorization":"Bearer "+self.secrets["export"]},
                                json=dict(type=kind,reference=ref),timeout=10)
        answer.raise_for_status()
        return answer.json()

    def controls(self, order, qty):
        # Seed only a running dispatch. Reporting, quality release and receipt use the normal role APIs.
        work = self.db.one("SELECT w.plan_id,w.plan_item_id,w.material_id FROM work_order w "
                           "JOIN production_plan_item pi ON pi.plan_item_id=w.plan_item_id AND pi.plan_id=w.plan_id "
                           "JOIN customer_order_item i ON i.order_item_id=pi.order_item_id WHERE i.order_id=%s AND w.work_order_no=%s",
                           order, "WO202612001" if order==172 else "WO202612002")
        tag="GPH"+uuid.uuid4().hex[:8].upper()
        owner=self.api.data("/auth/userInfo",user=previous.OP)["userId"]
        with self.db.connection() as db, db.cursor() as c:
            db.begin()
            c.execute("INSERT INTO work_order (work_order_no,plan_id,plan_item_id,material_id,planned_quantity,completed_quantity,status) "
                      "VALUES(%s,%s,%s,%s,%s,0,'PRODUCING')",(tag+"-WO",work["plan_id"],work["plan_item_id"],work["material_id"],qty))
            wid=c.lastrowid
            c.execute("INSERT INTO equipment(equipment_code,equipment_name,equipment_type,status) VALUES(%s,'图谱演练设备','支架线','IDLE')",(tag+"-EQ",))
            eq=c.lastrowid
            c.execute("SELECT step_id FROM process_step WHERE step_name='支架底座装配' ORDER BY step_id LIMIT 1")
            step=c.fetchone()["step_id"]
            c.execute("INSERT INTO dispatch_task(dispatch_no,work_order_id,step_id,operator_id,equipment_id,assigned_quantity,accepted_quantity,completed_quantity,status) "
                      "VALUES(%s,%s,%s,%s,%s,%s,%s,0,'PRODUCING')",(tag+"-DT",wid,step,owner,eq,qty,qty))
            did=c.lastrowid
            db.commit()
        return dict(order=order, work=tag+"-WO", workId=wid, dispatch=tag+"-DT", dispatchId=did, qty=qty)

    def business(self, case, inbound):
        now=self.db.value("SELECT NOW()")
        report=self.api.action(previous.OP,"submitReport",dispatchId=case["dispatch"],reportQty=case["qty"],
                requestId=uuid.uuid4().hex,startTime=(now-timedelta(minutes=3)).strftime("%Y-%m-%d %H:%M:%S"),
                endTime=(now-timedelta(minutes=1)).strftime("%Y-%m-%d %H:%M:%S"))
        case["report"]=report["id"]
        case["inspection"]=report.get("inspectionNo") or self.api.action(previous.OP,"submitToInspection",dispatchId=case["dispatch"])
        header=self.db.one("SELECT inspection_id id,batch_no batch FROM quality_inspection WHERE inspection_no=%s AND work_order_id=%s",
                           case["inspection"],case["workId"])
        case.update(inspectionId=header["id"],batch=header["batch"])
        if inbound:
            self.api.data("/quality/inspection/pass",{"inspectionId":header["id"],"sampleQuantity":2,"qualifiedQuantity":2,
                          "unqualifiedQuantity":0,"remark":"独立图谱停机演练"})
            state=json.loads(self.db.value("SELECT state_json FROM mes_core_runtime_state WHERE state_key='core'"))
            task,=[t for t in state["inboundTasks"] if t["refNo"]==case["inspection"] and t["status"]=="待入库"]
            review=self.api.data("/warehouse/reconciliation/inbound-review",{"taskId":task["id"]},previous.WH)
            assert review["allowed"] and review["released"]==case["qty"]
            slot=self.api.data("/warehouse/slots/available?category=FINISHED",user=previous.WH)[0]["slotCode"]
            self.api.action(previous.WH,"confirmInbound",taskId=task["id"],reviewVersion=review["version"],slotCode=slot)
            ledger=self.db.one("SELECT t.transaction_no receipt,t.quantity posted,i.quantity_on_hand book FROM inventory_transaction t "
                "JOIN inventory i ON i.inventory_id=t.inventory_id WHERE t.related_work_order_id=%s AND t.transaction_type='PRODUCT_IN'",case["workId"])
            assert ledger["posted"]==ledger["book"]==case["qty"]
            case.update(ledger,slot=slot)
        def published():
            rows=self.db.rows("SELECT event_id id,event_type type,aggregate_id reference,status FROM mes_event_outbox "
                "WHERE aggregate_id IN (%s,%s) ORDER BY created_at,event_id",case["report"],case["inspection"])
            return rows if rows and all(e["status"]=="PUBLISHED" for e in rows) else None
        case["events"]=wait(published)
        assert {"production.reported","quality.inspection.submitted"} <= {v["type"] for v in case["events"]}
        if inbound:assert "warehouse.inbound.confirmed" in {v["type"] for v in case["events"]}
        assert all(self.scope(e["type"],e["reference"])==[case["order"]] for e in case["events"])

    def queues(self):
        binaries=Path(r"D:\mes-training-p1\command-center-20261206-160156-467")
        env=dict(os.environ,ERLANG_HOME=str(binaries/"otp"),RABBITMQ_CTL_ERL_ARGS="+S 1:1 +A 2")
        args=[str(binaries/"mq/rabbitmq_server-4.2.0/sbin/rabbitmqctl.bat"),"-q","-n","mesgraphp2@localhost","list_queues","name","messages_ready","messages_unacknowledged"]
        res=subprocess.run(args,env=env,capture_output=True,timeout=20,check=True)
        result={}
        for line in res.stdout.decode("utf8",errors="replace").splitlines():
            fields=line.split()
            if len(fields)==3 and fields[0].startswith(projection.QUEUE):
                result[fields[0]]=[int(fields[1]),int(fields[2])]
        assert len(result)==3
        return result

    def redeliver(self, event):
        body=self.db.value("SELECT payload FROM mes_event_outbox WHERE event_id=%s",event)
        assert json.loads(body)["eventId"]==event
        credentials=pika.PlainCredentials("graph_training",self.secrets["rabbit"])
        with pika.BlockingConnection(pika.ConnectionParameters("127.0.0.1",26872,credentials=credentials)) as conn:
            ch=conn.channel();ch.confirm_delivery()
            for _ in range(3):
                ch.basic_publish("",projection.QUEUE,body.encode("utf8"),mandatory=True,
                    properties=pika.BasicProperties(delivery_mode=2,content_type="application/json",message_id=event))
        def drained():
            counts=self.queues()
            return counts if not any(sum(v) for v in counts.values()) else None
        return dict(eventId=event,copies=3,payloadSHA256=hashlib.sha256(body.encode()).hexdigest(),queues=wait(drained))

    def run_phase(self, phase, record):
        if phase=="baseline":
            record["baseline"]={str(i):self.verified(i) for i in (172,173)}
            self.api.request("/training/graph/172",user=None,expected=401)
            self.api.request("/training/graph/172",user=previous.OP,expected=403)
            self.api.request("/training/graph/174",user=MANAGER,expected=403)
            internal=self.client.get("http://127.0.0.1:28988/ai-internal/training-graph/snapshot/174",
                                     headers={"Authorization":"Bearer "+self.secrets["export"]})
            assert internal.status_code==403
            record["access"]={"anonymous":401,"operator":403,"outsideOrder":403,"outsideInternalOrder":403}
            record["initialBrowser"]=self.web("baseline")
        elif phase=="online":
            case=self.controls(172,2);record["online"]=case;self.business(case,False)
            current=self.verified(172)
            assert "Report:"+str(self.db.value("SELECT report_id FROM work_report WHERE report_no=%s",case["report"])) in current["businessNumbers"]
            assert current["generation"]!=record["baseline"]["172"]["generation"]
            assert self.verified(173)["generation"]==record["baseline"]["173"]["generation"]
            before=self.releases()
            event=next(e["id"] for e in case["events"] if e["type"]=="production.reported")
            duplicate=self.redeliver(event)
            after=self.verified(172)
            assert after==current and before==self.releases()
            record["duplicate"]=dict(duplicate,generation=after["generation"],before=before,after=self.releases(),
                                     nodes=after["nodeCount"],edges=after["edgeCount"])
            record["onlineGraph"]=after
        elif phase=="offline":
            assert not previous.has_listener(28474) and not previous.has_listener(28687)
            assert self.graph(173)["code"]==503
            case=self.controls(173,3);record["offline"]=case;self.business(case,True)
            assert self.graph(173)["code"]==503
            record["outage"]={"graphCode":503,"httpListening":False,"boltListening":False,"queues":self.queues(),
                              "browser":self.web("offline",True)}
        elif phase=="recovered":
            graphs={str(i):self.verified(i) for i in (172,173)}
            assert graphs["172"]["generation"]==record["onlineGraph"]["generation"]
            assert graphs["173"]["generation"]!=record["baseline"]["173"]["generation"]
            case=record["offline"]
            for no in (case["work"],case["dispatch"],case["report"],case["inspection"],case["receipt"]):
                assert no in graphs["173"]["businessNumbers"].values()
            for order in ("172","173"):
                old=record["baseline"][order];now=graphs[order]
                assert all(e in now["edges"] for e in old["edges"])
                for n in old["nodes"]:
                    match=next(v for v in now["nodes"] if n["id"]==v["id"])
                    # Decimal fields were serialized as strings in the previous phase.
                    assert json.loads(json.dumps(match,default=str))==n,n["id"]
            def drained():
                q=self.queues()
                return q if all(sum(v)==0 for v in q.values()) else None
            record["finalQueues"]=wait(drained,45)
            record["recovered"]=graphs
            record["finalBrowser"]=self.web("recovered")
            record["passed"]=True
        elif phase=="gap":
            case=record["online"]
            before=self.verified(172)
            other=self.verified(173)["generation"]
            count=lambda: self.db.value("SELECT count(*) FROM mes_event_outbox WHERE aggregate_id=%s",case["inspection"])
            prior=count()
            profile=dict(self.api.data("/auth/userInfo",user=MANAGER),roleKey="manager")
            with sync_playwright() as pw:
                browser=pw.chromium.launch(executable_path=os.environ["MES_TEST_CHROMIUM"],headless=True)
                try:
                    ctx=browser.new_context()
                    ctx.route("https://fonts.googleapis.com/**",lambda route:route.abort())
                    ctx.add_init_script("sessionStorage.setItem('token',"+json.dumps(self.api.tokens[MANAGER])+
                        ");sessionStorage.setItem('userInfo',"+json.dumps(json.dumps(profile))+");")
                    pg=ctx.new_page()
                    reads=[]
                    def capture(reply):
                        if reply.url.endswith("/api/training/graph/172"):
                            result=reply.json()
                            reads.append(dict(code=result["code"],generation=(result.get("data") or {}).get("generation")))
                    pg.on("response",capture)
                    pg.goto(previous.BASE+"/production/work-order",wait_until="domcontentloaded")
                    pg.get_by_role("button",name="关系追溯").click()
                    badge=pg.get_by_test_id("graph-verification")
                    expect(badge).to_contain_text(f"{before['nodeCount']} 个节点")
                    provenance=pg.get_by_role("dialog").locator("details pre")
                    assert before["generation"] in provenance.text_content()
                    start=time.monotonic()
                    self.api.data("/quality/inspection/items/save",dict(inspectionId=case["inspectionId"],items=[
                        dict(itemCode="GRAPH-HDMI",itemName="独立图谱对账",standardValue="有信号",measuredValue="有信号",result="PASSED")]))
                    expect(badge).to_contain_text(f"{before['nodeCount']+1} 个节点",timeout=90000)
                    elapsed=round(time.monotonic()-start,2)
                    assert count()==prior
                    after=self.verified(172)
                    assert after["generation"]!=before["generation"] and self.verified(173)["generation"]==other
                    expect(provenance).to_contain_text(after["generation"])
                    record["silentChange"]=dict(inspection=case["inspection"],before=before["generation"],after=after["generation"],
                        beforeCount=prior,afterCount=count(),elapsedSeconds=elapsed,browserRequests=reads,
                        sameOpenDialog=True,verified=after,otherGeneration=other)
                finally:
                    browser.close()


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run",type=Path,required=True)
    parser.add_argument("--phase",choices=("baseline","online","offline","recovered","gap"),required=True)
    args=parser.parse_args();audit=Audit(args.run.resolve())
    path=audit.run/"graph-sync-audit.json"
    record=read(path) if path.exists() else {"started":previous.now(),"passed":False,"steps":[]}
    try:
        audit.run_phase(args.phase,record)
        record["steps"].append(dict(phase=args.phase,at=previous.now()))
        print(args.phase,"verified",flush=True)
    finally:
        record["updated"]=previous.now()
        path.write_text(json.dumps(record,ensure_ascii=False,indent=2,default=str),encoding="utf-8")
        audit.driver.close()
