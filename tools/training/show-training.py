"""Read-only teaching probes for the local training stack. No failover or write simulation."""
import argparse
import csv
import getpass
import json
from pathlib import Path
import re
import subprocess
import sys
from datetime import datetime

import requests

ROOT = Path(__file__).resolve().parents[2]
API = "http://127.0.0.1:28090/api"
HISTORY = {"production": "生产报工", "quality": "质检历史", "inventory": "库存流水"}


def terminal_line(raw):
    """Only show teaching events and selected fields from the graph worker."""
    source, sep, line = raw.partition("|")
    if not sep:
        return
    service = re.sub(r"-\d+$", "", source.strip())
    stamp, _, line = line.strip().partition(" ")
    if service == "graph-sync":
        try:
            event = json.loads(line)
        except ValueError:
            return
        if not isinstance(event, dict) or not isinstance(event.get("action"), str) or not re.fullmatch(r"[a-z._-]{1,40}", event["action"]):
            return
        message = "[Neo4j] 同步任务=" + event["action"]
        if isinstance(event.get("changed"), bool):
            message += " 图谱变更=" + ("是" if event["changed"] else "否")
    elif service in {"mes-a", "mes-b", "notification-service"}:
        prefix, tag, message = line.partition("[MES]")
        if not tag or not prefix.endswith((" - ", " : ")):
            return
        trace = re.search(r"trace=([0-9a-f]{32})\b", prefix)
        if trace:
            message += " trace=" + trace[1][:12]
    else:
        return
    try:
        local = datetime.fromisoformat(stamp[:23] + "+00:00").astimezone()
    except ValueError:
        return
    return f"{local:%H:%M:%S}.{local.microsecond // 1000:03} {service} {message.strip()}"


def terminal(stage, follow):
    if not stage:
        stage = Path((ROOT / "tmp/all-training-stage.txt").read_text(encoding="utf-8-sig").splitlines()[0].strip())
    deploy = ROOT / "backend/deploy/training"
    command = ["docker", "compose", "-p", "mes-training-20261130", "--env-file", str(stage / "stack.env"),
               "-f", str(deploy / "compose.yaml"), "-f", str(deploy / "graph-sync.yaml"),
               "--profile", "apps", "--profile", "graph", "logs", "--no-color", "--timestamps",
               "--since", "1s" if follow else "5m"]
    if follow:
        command.append("--follow")
    print("MES 实时日志 · Ctrl+C 退出" if follow else "MES 最近 5 分钟", flush=True)
    with subprocess.Popen(command + ["mes-a","mes-b","notification-service","graph-sync"],
                          stdout=subprocess.PIPE, encoding="utf-8", errors="replace") as process:
        try:
            # Compose can return the backlog in separate batches per container.
            rows = process.stdout if follow else sorted(process.stdout, key=lambda row: row.partition("|")[2].lstrip()[:30])
            for raw in rows:
                line = terminal_line(raw)
                if line:
                    print(line, flush=True)
            return process.wait()
        except KeyboardInterrupt:
            process.terminate()
            return 0


def database_status(stage):
    import pymysql
    settings = json.loads((stage / "stack-private.json").read_text(encoding="utf-8-sig"))
    if settings["project"] != "mes-training-20261130":
        raise ValueError("unexpected environment")
    servers = []
    for port in (23306, 23307):
        with pymysql.connect(host="127.0.0.1", port=port, user="mes_training_read",
                             password=settings["readPassword"], database="mes_training",
                             cursorclass=pymysql.cursors.DictCursor, connect_timeout=4, read_timeout=5) as db:
            with db.cursor() as cursor:
                cursor.execute("SELECT @@server_id id, @@read_only ro, @@global.gtid_executed gtid")
                server = cursor.fetchone()
                servers.append(server)
                print(f"MySQL {server['id']}  端口 {port}  read_only={server['ro']}")
                if port == 23307:
                    cursor.execute("SHOW REPLICA STATUS")
                    status = cursor.fetchone()
                    if not status:
                        raise ValueError("replication not configured")
                    cursor.execute("SELECT GTID_SUBSET(%s, @@global.gtid_executed) AS covered", (servers[0]["gtid"],))
                    covered = bool(servers[0]["gtid"]) and cursor.fetchone()["covered"] == 1
                    seconds = status["Seconds_Behind_Source"]
                    print(f"复制来源 {status['Source_Server_Id']}  接收线程 {status['Replica_IO_Running']}  "
                          f"应用线程 {status['Replica_SQL_Running']}  延迟 {str(seconds) + ' 秒' if seconds is not None else '未知'}")
                    print("事务集合 GTID", "已追平" if covered else "未确认追平")
    primary, replica = servers
    if (primary["ro"] or not replica["ro"] or primary["id"] == replica["id"] or
            status["Source_Server_Id"] != primary["id"] or not covered or
            status["Replica_IO_Running"] != "Yes" or status["Replica_SQL_Running"] != "Yes"):
        raise ValueError("replication needs attention")
    return primary["id"], replica["id"]


def query_routes(session, accounts):
    if accounts.is_file():
        with accounts.open(encoding="utf-8-sig", newline="") as f:
            password = next(row["password"] for row in csv.DictReader(f) if row["username"] == "admin")
    else:
        password = getpass.getpass("请输入本机实训 admin 密码（不回显） ")
    login = session.post(API + "/auth/login", json={"username": "admin", "password": password},
                         allow_redirects=False, timeout=10)
    if login.status_code != 200 or login.json().get("code") != 200:
        raise ValueError("login failed")
    session.headers["Authorization"] = "Bearer " + login.json()["data"]["token"]

    def get(path, primary=False):
        response = session.get(API + path, headers={"X-MES-Primary": "true"} if primary else {},
                               allow_redirects=False, timeout=10)
        if response.status_code != 200 or response.json().get("code") != 200:
            raise ValueError("endpoint unavailable")
        return response.json()["data"], response.headers

    metrics, _ = get("/training/operations")
    caught_up = metrics["replica"].get("caughtUpToPrimaryGTID") is True
    print("接口采样", metrics["instanceId"], "  GTID", "已追平" if caught_up else "未确认追平")
    print("Memcached 命中", metrics["cache"].get("hits", "未启用"),
          "  回源", metrics["cache"].get("contentLoads", "未知"),
          "  WebSocket 已认证连接", metrics.get("authenticatedWebsockets", "未知"))
    broker = metrics["broker"]
    print("RabbitMQ 可达", broker.get("reachable", "未启用"),
          "  待消费", broker.get("notificationReady", "未知"), "  死信", broker.get("deadLetters", "未知"))
    print("\n历史查询  请求方式  MES节点  实际数据库  返回行数  请求编号前12位")
    results = {"primary": set(), "replica": set()}
    split = caught_up
    for kind, name in HISTORY.items():
        for forced in (False, True):
            data, headers = get("/training/history/" + kind, forced)
            role = data["route"]
            server = int(data["serverId"])
            node = headers.get("X-MES-Instance", "-")
            trace = headers.get("X-Trace-Id", "-")
            if not re.fullmatch(r"[A-Za-z0-9_.-]{1,64}", node) or not re.fullmatch(r"[a-f0-9]{32}|-", trace):
                raise ValueError("unexpected response metadata")
            if headers.get("X-MES-DB-Server-Id", str(server)) != str(server):
                raise ValueError("server id mismatch")
            results[role].add(server)
            split &= role == ("primary" if forced else "replica")
            print(name, "指定主库" if forced else "自动选库", node,
                  "主库" if role == "primary" else "从库", server, f"{len(data['rows']):>5}", "   " + trace[:12])
    if not split or len(results["primary"]) != 1 or results["primary"] & results["replica"]:
        raise ValueError("check routing and fallback")
    return results


def main():
    parser = argparse.ArgumentParser(description="本机实训读写分离演示，不执行写入或停库操作")
    parser.add_argument("--stage", type=Path, help="实训私有目录，指定后额外检查主从复制线程")
    parser.add_argument("--accounts", type=Path, default=ROOT / "tools/performance/jmeter/accounts.local.csv")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--follow", action="store_true", help="只跟随 Docker 实时日志，Ctrl+C 退出")
    mode.add_argument("--recent", action="store_true", help="只显示过去 5 分钟的实训日志")
    args = parser.parse_args()
    if args.follow or args.recent:
        return terminal(args.stage, args.follow)
    print("MES 实训环境  |  读写分离检查  | ", datetime.now().strftime("%Y-%m-%d %H:%M:%S"))
    print("两种方式都只查询。指定主库模拟刚提交后取最新值，不代表发生了一笔写入。")
    ok = True
    ids = None
    if args.stage:
        try:
            ids = database_status(args.stage)
        except Exception:
            print("数据库检查未通过，请检查实训目录、PyMySQL、只读账号、端口和复制状态。")
            ok = False
    try:
        with requests.Session() as session:
            session.trust_env = False
            seen = query_routes(session, args.accounts)
        if ids and (seen["primary"] != {ids[0]} or seen["replica"] != {ids[1]}):
            print("应用返回的编号与实训数据库不一致。")
            ok = False
    except Exception:
        print("未确认完整分流。请核对 28090 实训入口、管理员登录、主从配置和回退状态。")
        ok = False
    if ok:
        print("三类普通历史查询均命中从库，指定主库查询均命中主库。")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
