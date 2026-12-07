"""Windows P2 live acceptance; mutations are restricted to the previous audited MySQL/Neo4j training copy."""
import argparse
from importlib import import_module
import json
import os
from pathlib import Path
import time
import uuid

import pymysql
import requests
from playwright.sync_api import sync_playwright, expect

graph=import_module("graph-sync-audit")
prev=graph.previous
BASE=prev.BASE
ADMIN="admin"
STAGE=graph.STAGE
GRAPH=STAGE/"graph-sync-20261206-203906512"


def wait(check, seconds=50):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        obj=check()
        if obj:return obj
        time.sleep(.45)
    raise AssertionError("timed out waiting for "+check.__name__)


class TracedApi(prev.Api):
    def __init__(self, original):
        super().__init__()
        self.tokens.update(original.tokens)
        self.journal=[]

    def request(self,path,body=None,user=prev.QC,primary=False,params=None,expected=200):
        trace=uuid.uuid4().hex
        headers={"X-Trace-Id":trace}
        if user:
            if user not in self.tokens:self.login(user)
            headers["Authorization"]="Bearer "+self.tokens[user]
        if primary:headers["X-MES-Primary"]="true"
        answer=self.client.request("GET" if body is None else "POST",BASE+"/api"+path,headers=headers,
                                   params=params,json=body,timeout=25)
        data=answer.json()
        assert data["code"]==expected,(path,data.get("code"),data.get("message"))
        assert answer.headers["X-Trace-Id"]==trace and answer.headers["X-MES-Instance"]=="mes-p2-a"
        sid=answer.headers.get("X-MES-DB-Server-Id")
        if body is not None or sid:
            self.journal.append(dict(path=path,action=(body or {}).get("action"),code=data["code"],traceId=trace,
                                     node=answer.headers["X-MES-Instance"],serverId=int(sid) if sid else None))
        return data.get("data"),int(sid) if sid else None


class Acceptance:
    def __init__(self, run):
        assert run.parent==STAGE and run.name.startswith("operations-")
        self.run=run
        self.g=graph.Audit(GRAPH)
        self.db=self.g.db
        self.api=TracedApi(self.g.api)
        self.g.api=self.api
        self.api.login(ADMIN)
        cfg=graph.read(STAGE/"private.json")
        self.rep=prev.Node(STAGE,cfg,True)
        self.db.guard()
        self.clock=lambda: int(time.time()*1000)

    def ops(self,path,params=None):
        return self.api.data("/training/operations"+path,user=ADMIN,params=params)

    def live(self):
        return self.ops("")

    def alerts(self,kind,status="ACTIVE"):
        return [r for r in self.ops("/alerts",dict(status=status,limit=200)) if r["kind"]==kind]

    def incident(self,id):
        return self.ops("/alerts/"+str(id))

    def active(self, kind, phase=None):
        def found():
            rows=self.alerts(kind)
            assert len(rows)<=1,rows
            return rows[0] if rows and (not phase or rows[0]["phase"]==phase) else None
        return wait(found)

    def closed(self, ident):
        def done():
            detail=self.incident(ident)
            return detail if detail["row"]["closedAt"] is not None else None
        return wait(done,70)

    def ledger(self,expected,no=None):
        data,sid=self.api.request("/warehouse/transactions/list",user=prev.WH)
        assert expected==sid,(expected,sid)
        if no:assert len([r for r in data if r["id"]==no])==1
        return self.api.journal[-1]

    def logs(self,**filters):
        return self.ops("/logs",dict(limit=200,**filters))

    def baseline(self,report):
        self.rep.guard()
        prev.caught_up(self.db,self.rep)
        state=self.live()
        assert state["replica"]["state"]==state["graph"]["state"]=="HEALTHY" and state["primaryServerId"]==101
        trace=self.ledger(102)["traceId"]
        actual=wait(lambda:next((r for r in self.logs(traceId=trace) if r["dbServerId"]==102),None))
        for path in ("","/history","/alerts","/logs"):
            self.api.request("/training/operations"+path,user=graph.MANAGER,expected=403)
            self.api.request("/training/operations"+path,user=None,expected=401)
        raw=requests.get("http://127.0.0.1:28988/ai-internal/training-operations/sample",
                         headers={"Authorization":"Bearer "+self.api.tokens[ADMIN]},timeout=6)
        assert raw.status_code==401
        report["initial"]={"replica":state["replica"],"graph":state["graph"],"node":state["instanceId"],
                           "ledgerLog":actual,"active":self.ops("/alerts",dict(status="ACTIVE")),"sample":self.ops("/history")["latest"]}
        report["access"]={"anonymous":401,"manager":403,"humanTokenOnInternalCollector":401}

    def mysql(self,report):
        db,rep=self.db,self.rep
        original_uuid=rep.guard()
        prev.caught_up(db,rep)
        prior=graph.read(GRAPH/"graph-sync-audit.json")["online"]
        task_state=json.loads(db.value("SELECT state_json FROM mes_core_runtime_state WHERE state_key='core'"))["inboundTasks"]
        candidate=next((t for t in task_state if t.get("refNo")==prior["inspection"] and t["status"]=="待入库"),None)
        if candidate:
            case=prior.copy()
        else:
            case=self.g.controls(172,2);self.g.business(case,False)
            self.api.data("/quality/inspection/pass",dict(inspectionId=case["inspectionId"],sampleQuantity=2,qualifiedQuantity=2,unqualifiedQuantity=0))
            task_state=json.loads(db.value("SELECT state_json FROM mes_core_runtime_state WHERE state_key='core'"))["inboundTasks"]
            candidate=next(t for t in task_state if t.get("refNo")==case["inspection"] and t["status"]=="待入库")
        task=candidate["id"];no="ITQI"+str(case["inspectionId"]);qty=case["qty"]
        check="SELECT COUNT(*) FROM inventory_transaction WHERE transaction_no=%s"
        assert db.value(check,no)==0
        prev.caught_up(db,rep)
        result=dict(inspection=case["inspection"],batch=case["batch"],task=task,receipt=no,qty=qty,steps=[])
        report["mysql"]=result
        restore=False
        try:
            rep.guard();restore=True;rep.execute("STOP REPLICA SQL_THREAD")
            review=self.api.data("/warehouse/reconciliation/inbound-review",{"taskId":task},prev.WH)
            assert review["allowed"] and review["released"]==qty
            slot=self.api.data("/warehouse/slots/available?category=FINISHED",user=prev.WH)[0]["slotCode"]
            self.api.action(prev.WH,"confirmInbound",taskId=task,slotCode=slot,reviewVersion=review["version"])
            replica_state=rep.one("SHOW REPLICA STATUS")
            direct=dict(primary=db.value(check,no),replica=rep.value(check,no),io=replica_state["Replica_IO_Running"],
                        sqlThread=replica_state["Replica_SQL_Running"],gtidSubset=rep.value("SELECT GTID_SUBSET(%s,@@GLOBAL.gtid_executed)",db.value("SELECT @@GLOBAL.gtid_executed")))
            assert direct==dict(primary=1,replica=0,io="Yes",sqlThread="No",gtidSubset=0)
            active=self.active("MYSQL_REPLICA","LAGGING");ident=active["id"]
            lag=self.ledger(101,no)
            result.update(directLag=direct,id=ident,slot=slot,lag=lag)
            result["steps"].append(self.incident(ident))
            rep.guard()
            try:rep.execute("SHUTDOWN")
            except pymysql.OperationalError as exc:
                if exc.args[0] not in (2006,2013):raise
            prev.wait_for(lambda:not prev.has_listener(23807),15,"replica shutdown")
            assert self.active("MYSQL_REPLICA","UNREACHABLE")["id"]==ident
            down=self.ledger(101,no)
            result["outage"]=dict(portListening=prev.has_listener(23807),read=down,probe=self.live()["replica"])
            assert self.live()["replica"]["state"]=="UNREACHABLE"
            result["steps"].append(self.incident(ident))
            prev.restart_replica(STAGE,rep);prev.caught_up(db,rep);restore=False
            assert original_uuid==rep.guard() and rep.value(check,no)==1
            def rerouted():
                _,sid=self.api.request("/warehouse/transactions/list",user=prev.WH)
                return self.api.journal[-1] if sid==102 else None
            result["returned"]=wait(rerouted)
            result["timeline"]=self.closed(ident)
            tl=result["timeline"]["timeline"]
            assert [r["action"] for r in tl].count("OPEN")==1 and [r["action"] for r in tl].count("RECOVER")==1
            assert any(r["phase"]=="UNREACHABLE" for r in tl) and any(r["phase"]=="LAGGING" for r in tl)
            assert any(e["action"]=="EVIDENCE" and e["facts"]["dbServerId"]==101 for e in tl),tl
            result["logs"]={}
            for k,sv in [(lag["traceId"],101),(down["traceId"],101),(result["returned"]["traceId"],102)]:
                data=wait(lambda: [e for e in self.logs(traceId=k) if e["dbServerId"]==sv])
                result["logs"][k]=data
            result["finalBalances"]=db.one("SELECT t.quantity posted,i.quantity_on_hand book FROM inventory_transaction t "
                "JOIN inventory i ON t.inventory_id=i.inventory_id WHERE t.transaction_no=%s",no)
            assert result["finalBalances"]=={"posted":qty,"book":qty}
            result["history"]=self.ops("/history",dict(hours=1,node="mes-p2-a"))
            assert {0,1,2}<={p["replicaLevel"] for p in result["history"]["points"]}
        finally:
            if restore:
                prev.restart_replica(STAGE,rep)
                prev.caught_up(db,rep)

    def graph_down(self,report):
        assert not prev.has_listener(28474) and not prev.has_listener(28687)
        alert=self.active("GRAPH_SYNC")
        ident=alert["id"]
        assert self.g.graph(173)["code"]==503
        case=self.g.controls(173,3)
        report["graph"]=dict(id=ident,case=case,initial=self.incident(ident))
        self.g.business(case,True)
        matching=self.active("GRAPH_SYNC","DOWN_BACKLOG")
        assert matching["id"]==ident
        probe=self.live()["graph"]
        queued=wait(lambda: (lambda z:z if z.get("queues") and z["queues"]["ready"]+z["queues"]["retry"]>0 else None)(self.live()["graph"]))
        audit_events=self.db.rows("SELECT event_id eventId,trace_id traceId,event_type type,status FROM mes_event_outbox "
            "WHERE aggregate_id IN (%s,%s) ORDER BY created_at,event_id",case["report"],case["inspection"])
        assert all(v["status"]=="PUBLISHED" for v in audit_events) and case["posted"]==case["book"]==3
        ev=next(e for e in audit_events if e["type"]=="production.reported")
        call=next(r for r in self.api.journal if r["action"]=="submitReport")
        assert call["traceId"]==ev["traceId"] and call["code"]==200
        retry=wait(lambda:[r for r in self.logs(node="graph-p2",eventId=ev["eventId"]) if r["action"]=="retry"])
        assert all(e["traceId"]==ev["traceId"] for e in retry)
        def linked():
            d=self.incident(ident)
            return d if d["row"]["eventId"] else None
        report["graph"].update(nodeProbe=probe,backlogProbe=queued,brokerQueues=self.g.queues(),outbox=audit_events,
                 request=call,exampleEvent=ev,graphRetryLog=retry,whileOffline=wait(linked))

    def paused_worker(self,report):
        rec=report["graph"];ident=rec["id"]
        assert prev.has_listener(28474) and prev.has_listener(28687)
        def out_of_date():
            p=self.live()["graph"]
            return p if p.get("reachable") and (p.get("unmatched") or 0)>0 else None
        probe=wait(out_of_date)
        assert self.g.graph(173)["code"]==409
        def still_open():
            p=self.incident(ident)
            return p if p["row"]["phase"] in ("BACKLOG","CATCHING_UP") and p["row"]["closedAt"] is None else None
        rec["graphUpBeforeConsumer"]=dict(probe=probe,incident=wait(still_open))

    def graph_recovered(self,report):
        rec=report["graph"];ident=rec["id"];case=rec["case"]
        verified=self.g.verified(173)
        assert all(v in verified["businessNumbers"].values() for v in (case["work"],case["report"],case["inspection"],case["receipt"]))
        rec["verified"]=dict(generation=verified["generation"],hash=verified["fingerprint"],nodes=verified["nodeCount"],edges=verified["edgeCount"])
        end=self.closed(ident)
        rec["timeline"]=end
        ev=rec["exampleEvent"]
        def linked():
            rows=self.logs(eventId=ev["eventId"])
            return rows if {"retry","event","http"} <= {r["action"] for r in rows} else None
        rec["searchByEvent"]=wait(linked)
        rec["searchByTrace"]=self.logs(traceId=ev["traceId"])
        rec["searchByNode"]=self.logs(node="graph-p2",eventId=ev["eventId"])
        assert all(z["node"]=="graph-p2" for z in rec["searchByNode"])
        assert len({z["node"] for z in rec["searchByTrace"]})==2
        assert any(z["action"]=="http" and z["code"]==200 and z["path"]=="/mes/action" for z in rec["searchByEvent"])
        assert [x["action"] for x in end["timeline"]].count("OPEN")==[x["action"] for x in end["timeline"]].count("RECOVER")==1
        rec["healthyGraph"]=self.live()["graph"];rec["healthyQueues"]=self.g.queues()
        assert rec["healthyGraph"]["state"]=="HEALTHY" and rec["healthyGraph"]["unmatched"]==0
        assert all(sum(v)==0 for v in rec["healthyQueues"].values())
        rec["history"]=self.ops("/history",dict(hours=1,node="mes-p2-a"))

    def browser(self,report):
        profile=dict(self.api.data("/auth/userInfo",user=ADMIN),roleKey="admin")
        with sync_playwright() as pw:
            browser=pw.chromium.launch(executable_path=os.environ["MES_TEST_CHROMIUM"],headless=True)
            try:
                ctx=browser.new_context(viewport={"width":1550,"height":990})
                ctx.route("https://fonts.googleapis.com/**",lambda route:route.abort())
                ctx.add_init_script("sessionStorage.setItem('token',"+json.dumps(self.api.tokens[ADMIN])+
                                    ");sessionStorage.setItem('userInfo',"+json.dumps(json.dumps(profile))+");")
                pg=ctx.new_page();pg.set_default_timeout(14000)
                pg.goto(BASE+"/dashboard/admin",wait_until="domcontentloaded")
                pg.get_by_role("button",name="运行监控",exact=True).click()
                expect(pg.get_by_role("heading",name="运行监控",exact=True)).to_be_visible()
                expect(pg.locator(".plot canvas").first).to_be_visible()
                for key,name in (("mysql","MySQL 复制"),("graph","Neo4j 图谱同步")):
                    tr=pg.get_by_role("row").filter(has_text=name+" · #"+str(report[key]["id"]))
                    expect(tr).to_contain_text("已恢复")
                    tr.get_by_role("button",name="时间线").click()
                    drawer=pg.get_by_role("dialog")
                    expect(drawer).to_contain_text("产生告警")
                    expect(drawer).to_contain_text("自动解除")
                    if key=="mysql":
                        drawer.locator(".el-drawer__close-btn").click()
                        expect(drawer).not_to_be_visible()
                        tr.get_by_role("button",name="时间线").click()
                    drawer.get_by_role("button",name="查看事件日志" if key=="graph" else "查看请求日志").first.click()
                    expect(drawer).not_to_be_visible()
                ev=report["graph"]["exampleEvent"]
                pg.get_by_role("textbox",name="日志节点").fill("graph-p2")
                pg.get_by_role("textbox",name="eventId",exact=True).fill(ev["eventId"])
                pg.get_by_role("textbox",name="traceId",exact=True).fill("")
                pg.get_by_role("button",name="查询日志").click()
                expect(pg.locator(".logs .el-table__body").first).to_contain_text(ev["eventId"])
                expect(pg.locator(".logs .el-table__body").first).to_contain_text("图谱重试")
                pg.screenshot(path=str(self.run/"monitor-admin.png"),full_page=True)
                report["browser"]=dict(menu="系统管理工作台 → 运行监控",url=pg.url,charts=pg.locator(".plot canvas").count(),
                                        checkedIncidents=[report["mysql"]["id"],report["graph"]["id"]],logEvent=ev["eventId"])
            finally:browser.close()


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run",type=Path,required=True)
    parser.add_argument("--phase",choices=("baseline","mysql","graph_down","paused_worker","graph_recovered","browser"),required=True)
    args=parser.parse_args();audit=Acceptance(args.run.resolve())
    dest=args.run/"operations-acceptance.json"
    report=graph.read(dest) if dest.exists() else dict(started=prev.now(),steps=[])
    try:
        getattr(audit,args.phase)(report)
        report["steps"].append(dict(phase=args.phase,at=prev.now()))
        print(args.phase,"passed",flush=True)
    finally:
        dest.write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding="utf8")
        audit.g.driver.close()
