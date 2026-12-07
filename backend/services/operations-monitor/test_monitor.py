import gzip
import json
from pathlib import Path
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor

from history import DAY, History, now, project
from log_index import LogIndex
from main import query


class MonitorTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.folder=Path(self.tmp.name)
        self.path=self.folder/"history.sqlite3"
        self.history=History(self.path,2,2,2)
        self.start=now()

    def sample(self,t,node,replica,graph="HEALTHY"):
        if replica is None:return project(t,node,"a"*32,None)
        return project(t,node,"a"*32,dict(primaryServerId=101,replica={"state":replica},graph={"state":graph}))

    def cycle(self,n,a,b):
        t=self.start+2000*n
        self.history.save_cycle(t,[self.sample(t,"mes-a",a),self.sample(t,"mes-b",b)])

    def test_concurrent_nodes_and_restarts_share_one_incident(self):
        self.cycle(0,"LAGGING","HEALTHY")
        with ThreadPoolExecutor(max_workers=2) as pool:
            futures=[pool.submit(self.cycle,1,"LAGGING","LAGGING") for _ in range(2)]
            for f in futures:f.result()
        active=self.history.alerts("ACTIVE",100,10)
        self.assertEqual(len(active),1)
        ident=active[0]["id"]
        self.history=History(self.path,2,2,2)
        self.cycle(2,"UNREACHABLE","LAGGING")
        self.cycle(3,"HEALTHY",None)
        self.cycle(4,"HEALTHY","HEALTHY")
        self.assertEqual(self.history.alerts("ACTIVE",100,10)[0]["id"],ident)
        self.cycle(5,"HEALTHY","HEALTHY")
        self.cycle(6,"HEALTHY","HEALTHY")
        self.assertEqual(self.history.alerts("ACTIVE",100,10),[])
        events=self.history.incident(ident)["timeline"]
        self.assertEqual([(r["action"],r["phase"]) for r in events],
                         [("OPEN","LAGGING"),("CHANGE","UNREACHABLE"),("RECOVER","HEALTHY")])
        later=self.history.incident(ident,limit=2)
        self.assertEqual(len(later["timeline"]),2)
        self.assertEqual(len(self.history.incident(ident,later["nextBefore"],2)["timeline"]),1)
        self.cycle(7,"LAGGING","LAGGING");self.cycle(8,"LAGGING","LAGGING")
        self.assertNotEqual(self.history.alerts("ACTIVE",100,10)[0]["id"],ident)

    def test_log_rotation_partial_line_and_join_by_event(self):
        trace="b"*32;event="12345678-1234-1234-1234-1234567890ab"
        mes=self.folder/"mes.log";graph=self.folder/"graph.jsonl"
        index=LogIndex(self.history,[dict(node="mes-a",kind="mes",path=str(mes)),dict(node="projector",kind="graph",path=str(graph))])
        line=(f"2026-12-06T18:00:00,000 INFO [thread] trace={trace} x.RequestTraceFilter - http method=POST "
              f"path=/mes/action?private=discard status=200 elapsedMs=12 instance=mes-a businessCode=409 dbServerId=- forcedPrimary=false atMs={self.start}\n")
        mes.write_text(line,encoding="utf8")
        entry=json.dumps(dict(at=self.start/1000,node="projector",action="retry",event=event,traceId=trace,error="ServiceUnavailable",private="discard"))
        graph.write_text(entry,encoding="utf8")
        index.scan()
        self.assertEqual(self.history.logs(None,None,event,100,10),[])
        with graph.open("a",encoding="utf8") as f:f.write("\n")
        index.scan()
        archive=self.folder/"archive";archive.mkdir()
        with gzip.open(archive/"mes-today-1.log.gz","wb") as f:f.write(line.encode())
        mes.write_text("",encoding="utf8")
        index.scan()
        linked=self.history.logs(None,None,event,100,10)
        self.assertEqual({z["node"] for z in linked},{"mes-a","projector"})
        self.assertEqual(len(linked),2)
        self.assertNotIn("discard",str(linked))
        self.assertEqual([z["code"] for z in linked if z["action"]=="http"],[409])
        self.assertEqual(len(self.history.logs("projector",trace,None,100,10)),1)
        self.history.prune(self.start+8*DAY)
        self.assertFalse(self.history.logs(None,None,None,100,10))

    def test_unknown_and_partial_graph_recovery(self):
        def record(i,graph):
            t=self.start+i*2000
            self.history.save_cycle(t,[self.sample(t,"mes-a","HEALTHY",graph)])
        for i,phase in enumerate(["DOWN","DOWN_BACKLOG","BACKLOG","CATCHING_UP","UNKNOWN","HEALTHY"]):
            record(i,phase)
        ident=self.history.alerts("ACTIVE",100,10)[0]["id"]
        record(6,"HEALTHY")
        self.assertIsNotNone(self.history.incident(ident)["row"]["closedAt"])
        with self.assertRaises(ValueError):query(self.history,"/logs?eventId=invalid")
        with self.assertRaises(ValueError):query(self.history,"/history?hours=10000")


if __name__=="__main__":
    unittest.main()
