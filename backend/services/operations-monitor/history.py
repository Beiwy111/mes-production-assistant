"""Durable samples, incident state and a bounded, structured log index for one training cluster."""
from contextlib import contextmanager
import hashlib
import json
import sqlite3
import time

DAY = 86_400_000
RANK = {
    "MYSQL_REPLICA": {"LAGGING": 1, "UNREACHABLE": 2},
    "GRAPH_SYNC": {"CATCHING_UP": 1, "BACKLOG": 2, "INVALID": 3, "DOWN": 4, "DOWN_BACKLOG": 5},
}
FIELDS = ("at","node","traceId","available","primaryId","replica","graph","ready","retry","invalid","unmatched",
          "requests","errors","p95","heap","outboxPending")
DDL = """
CREATE TABLE IF NOT EXISTS samples(id INTEGER PRIMARY KEY, at INTEGER NOT NULL, node TEXT NOT NULL,
 traceId TEXT,available INTEGER NOT NULL,primaryId INTEGER,replica TEXT,graph TEXT,ready INTEGER,retry INTEGER,invalid INTEGER,
 unmatched INTEGER,requests INTEGER,errors INTEGER,p95 REAL,heap INTEGER,outboxPending INTEGER,UNIQUE(at,node));
CREATE INDEX IF NOT EXISTS sample_node_time ON samples(node,at);
CREATE TABLE IF NOT EXISTS rule(kind TEXT PRIMARY KEY,lastAt INTEGER NOT NULL,bad INTEGER NOT NULL,
 good INTEGER NOT NULL,firstAt INTEGER);
CREATE TABLE IF NOT EXISTS incidents(id INTEGER PRIMARY KEY,kind TEXT NOT NULL,phase TEXT NOT NULL,openedAt INTEGER NOT NULL,
 confirmedAt INTEGER NOT NULL,lastFaultAt INTEGER NOT NULL,closedAt INTEGER,node TEXT NOT NULL,
 traceId TEXT,eventId TEXT,evidenceTraceId TEXT);
CREATE UNIQUE INDEX IF NOT EXISTS one_active ON incidents(kind) WHERE closedAt IS NULL;
CREATE INDEX IF NOT EXISTS incident_time ON incidents(openedAt);
CREATE TABLE IF NOT EXISTS timeline(id INTEGER PRIMARY KEY,incident INTEGER NOT NULL REFERENCES incidents(id) ON DELETE CASCADE,
 at INTEGER NOT NULL,action TEXT NOT NULL,phase TEXT NOT NULL,node TEXT NOT NULL,traceId TEXT,eventId TEXT,facts TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS timeline_order ON timeline(incident,at,id);
CREATE TABLE IF NOT EXISTS logs(id INTEGER PRIMARY KEY,digest TEXT NOT NULL UNIQUE,at INTEGER NOT NULL,node TEXT NOT NULL,
 action TEXT NOT NULL,level TEXT NOT NULL,traceId TEXT,eventId TEXT,path TEXT,method TEXT,http INTEGER,code INTEGER,
 dbServerId INTEGER,forcedPrimary INTEGER,detail TEXT);
CREATE INDEX IF NOT EXISTS log_trace ON logs(traceId,at);
CREATE INDEX IF NOT EXISTS log_event ON logs(eventId,at);
CREATE INDEX IF NOT EXISTS log_node ON logs(node,at);
CREATE INDEX IF NOT EXISTS log_time ON logs(at);
CREATE TABLE IF NOT EXISTS offsets(source TEXT NOT NULL,identity TEXT NOT NULL,pos INTEGER NOT NULL,
 size INTEGER NOT NULL,mtime INTEGER NOT NULL,PRIMARY KEY(source,identity));
"""
LOG_FIELDS = ("at","node","action","level","traceId","eventId","path","method","http","code","dbServerId","forcedPrimary","detail")


def now():
    return time.time_ns() // 1_000_000


def rows(cursor):
    return [dict(r) for r in cursor]


def project(at, node, trace, snapshot):
    r = {"at":at, "node":node, "traceId":trace, "available":int(snapshot is not None)}
    if snapshot is None:
        return dict(r, replica="UNKNOWN", graph="UNKNOWN")
    replica = snapshot.get("replica", {})
    graph = snapshot.get("graph", {})
    queues = graph.get("queues") or {}
    req = snapshot.get("requests", {})
    return dict(r, primaryId=snapshot.get("primaryServerId"),replica=replica.get("state","DISABLED"), graph=graph.get("state","DISABLED"),
                ready=queues.get("ready"), retry=queues.get("retry"), invalid=queues.get("invalid"),
                unmatched=graph.get("unmatched"), requests=req.get("requests"), errors=req.get("errors"),
                p95=req.get("p95Ms"), heap=(snapshot.get("jvm") or {}).get("heapUsedBytes"),
                outboxPending=sum(int(x["records"]) for x in snapshot.get("outbox",[]) if x["status"] in ("PENDING","SENDING")))


def signal(samples, kind):
    key = "replica" if kind=="MYSQL_REPLICA" else "graph"
    candidates = [s for s in samples if s.get(key)!="DISABLED"]
    failed = [s for s in candidates if s.get(key) in RANK[kind]]
    if failed:
        worst=max(failed, key=lambda s:RANK[kind][s[key]])
        return worst[key], worst
    if candidates and all(s.get(key)=="HEALTHY" for s in candidates):
        return "HEALTHY", candidates[0]
    return "UNKNOWN", None


class History:
    def __init__(self, path, interval=10, open_after=2, close_after=2):
        self.path, self.interval = str(path), interval
        self.open_after, self.close_after = open_after, close_after
        with self.connection() as db:
            db.execute("PRAGMA journal_mode=WAL")
            db.executescript(DDL)

    @contextmanager
    def connection(self):
        db = sqlite3.connect(self.path, timeout=6)
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA foreign_keys=ON")
        try:
            with db:
                yield db
        finally:
            db.close()

    @staticmethod
    def transition(db, incident, at, action, phase, source, facts):
        db.execute("INSERT INTO timeline(incident,at,action,phase,node,traceId,eventId,facts) VALUES(?,?,?,?,?,?,?,?)",
                   (incident,at,action,phase,source["node"],source.get("traceId"),source.get("eventId"),
                    json.dumps(facts,ensure_ascii=False,separators=(",",":"))))

    def evaluate(self, db, kind, at, phase, sample):
        state = db.execute("SELECT * FROM rule WHERE kind=?",(kind,)).fetchone()
        if state and state["lastAt"] >= at: return
        bad = good = 0
        first = None
        if state and at-state["lastAt"] <= max(30_000,self.interval*3500):
            bad,good,first = state["bad"],state["good"],state["firstAt"]
        active = db.execute("SELECT * FROM incidents WHERE kind=? AND closedAt IS NULL",(kind,)).fetchone()
        if phase in RANK[kind]:
            bad,good,first=bad+1,0,first or at
            facts={k:sample.get(k) for k in ("replica",) if kind=="MYSQL_REPLICA"}
            if kind=="GRAPH_SYNC":
                facts={k:sample.get(k) for k in ("graph","ready","retry","invalid","unmatched")}
            if not active and bad>=self.open_after:
                ident=db.execute("INSERT INTO incidents(kind,phase,openedAt,confirmedAt,lastFaultAt,node,traceId) VALUES(?,?,?,?,?,?,?)",
                    (kind,phase,first,at,at,sample["node"],sample["traceId"])).lastrowid
                self.transition(db,ident,at,"OPEN",phase,sample,facts)
            elif active:
                db.execute("UPDATE incidents SET phase=?,lastFaultAt=? WHERE id=?",(phase,at,active["id"]))
                if phase!=active["phase"]:
                    self.transition(db,active["id"],at,"CHANGE",phase,sample,facts)
        elif phase=="HEALTHY":
            bad,good,first=0,good+1,None
            if active and good>=self.close_after:
                db.execute("UPDATE incidents SET closedAt=? WHERE id=?",(at,active["id"]))
                self.transition(db,active["id"],at,"RECOVER","HEALTHY",sample,
                                {k:sample.get(k) for k in ("replica","graph","ready","retry","invalid","unmatched")})
        else:
            bad,good,first=0,0,None
        db.execute("INSERT INTO rule VALUES(?,?,?,?,?) ON CONFLICT(kind) DO UPDATE SET lastAt=excluded.lastAt,"
                   "bad=excluded.bad,good=excluded.good,firstAt=excluded.firstAt",(kind,at,bad,good,first))

    def save_cycle(self, at, samples):
        with self.connection() as db:
            db.execute("BEGIN IMMEDIATE")
            db.executemany("INSERT OR IGNORE INTO samples("+",".join(FIELDS)+") VALUES("+",".join("?" for _ in FIELDS)+")",
                           [tuple(s.get(k) for k in FIELDS) for s in samples])
            for kind in RANK:
                phase,src=signal(samples,kind)
                self.evaluate(db,kind,at,phase,src)

    def attach_evidence(self):
        # Indexing may finish after recovery. Attach only real observations inside this incident's window.
        with self.connection() as db:
            db.execute("BEGIN IMMEDIATE")
            for incident in db.execute("SELECT * FROM incidents WHERE evidenceTraceId IS NULL AND (closedAt IS NULL OR closedAt>?)",(now()-DAY,)):
                lo,hi=incident["openedAt"],incident["closedAt"] or now()
                args=[]
                if incident["kind"]=="MYSQL_REPLICA":
                    sql=("SELECT * FROM logs WHERE action='http' AND dbServerId IN (SELECT primaryId FROM samples WHERE at BETWEEN ? AND ?) "
                         "AND forcedPrimary=0 AND (path='/warehouse/transactions/list' OR path LIKE '/quality/reports/history/%') ")
                    args.extend([lo,hi])
                else:
                    sql="SELECT * FROM logs WHERE action='retry' AND eventId IS NOT NULL "
                entry=db.execute(sql+"AND traceId IS NOT NULL AND at BETWEEN ? AND ? ORDER BY at LIMIT 1",(*args,lo,hi)).fetchone()
                if entry:
                    e=dict(entry)
                    db.execute("UPDATE incidents SET eventId=?,evidenceTraceId=? WHERE id=?",(e["eventId"],e["traceId"],incident["id"]))
                    self.transition(db,incident["id"],e["at"],"EVIDENCE",incident["phase"],e,
                                    {"action":e["action"],"path":e["path"],"dbServerId":e["dbServerId"],"detail":e["detail"]})

    def prune(self, at):
        with self.connection() as db:
            for table in ("logs","samples"):
                db.execute("DELETE FROM "+table+" WHERE at<?",(at-7*DAY,))
            db.execute("DELETE FROM incidents WHERE closedAt<?",(at-30*DAY,))
            db.execute("DELETE FROM offsets WHERE mtime<?",((at-8*DAY)*1_000_000,))

    def record_logs(self, source, identity, pos, size, mtime, data):
        with self.connection() as db:
            for item in data:
                values=[item.get(k) for k in LOG_FIELDS]
                key=hashlib.sha256(json.dumps(values,ensure_ascii=False,separators=(",",":")).encode()).hexdigest()
                db.execute("INSERT OR IGNORE INTO logs(digest,"+",".join(LOG_FIELDS)+") VALUES("+",".join("?" for _ in range(len(values)+1))+")",(key,*values))
            db.execute("INSERT OR REPLACE INTO offsets VALUES(?,?,?,?,?)",(source,identity,pos,size,mtime))

    def overview(self, hours, node):
        at=now()
        with self.connection() as db:
            newest=rows(db.execute("SELECT s.* FROM samples s JOIN (SELECT node,max(at) t FROM samples GROUP BY node) l "
                                   "ON s.node=l.node AND s.at=l.t ORDER BY s.node"))
            where="at>=?";args=[at-hours*3_600_000]
            if node: where+=" AND node=?"; args.append(node)
            bounds=db.execute("SELECT MIN(at),MAX(at),COUNT(*) FROM samples WHERE "+where,args).fetchone()
            bucket=max(1,((bounds[1] or 0)-(bounds[0] or 0))//179+1) if bounds[2]>180 else 1
            points=rows(db.execute("SELECT min(at) at,node,max(p95) p95,max(heap)/1048576.0 heapMiB,max(outboxPending) outboxPending,max(ready+retry) backlog,"
                "max(CASE graph WHEN 'HEALTHY' THEN 0 WHEN 'BACKLOG' THEN 1 WHEN 'CATCHING_UP' THEN 1 WHEN 'INVALID' THEN 1 "
                "WHEN 'DOWN' THEN 2 WHEN 'DOWN_BACKLOG' THEN 2 END) graphLevel,"
                "max(unmatched) unmatched,max(CASE replica WHEN 'HEALTHY' THEN 0 WHEN 'LAGGING' THEN 1 WHEN 'UNREACHABLE' THEN 2 END) replicaLevel,"
                "min(available) available FROM samples WHERE "+where+" GROUP BY node,CAST(at/? AS INTEGER) ORDER BY at",(*args,bucket)))
        return dict(latest=newest,points=points,bucketMs=bucket,intervalSeconds=self.interval,asOf=at,
                    openAfter=self.open_after,closeAfter=self.close_after)

    def alerts(self, status, before, limit):
        clauses=["id<?"]; args=[before]
        if status=="ACTIVE": clauses.append("closedAt IS NULL")
        if status=="RESOLVED": clauses.append("closedAt IS NOT NULL")
        with self.connection() as db:
            return rows(db.execute("SELECT * FROM incidents WHERE "+" AND ".join(clauses)+" ORDER BY id DESC LIMIT ?",(*args,limit)))

    def incident(self, ident, before=2**63-1, limit=100):
        with self.connection() as db:
            row=db.execute("SELECT * FROM incidents WHERE id=?",(ident,)).fetchone()
            if row is None: return None
            events=rows(db.execute("SELECT * FROM timeline WHERE incident=? AND id<? ORDER BY id DESC LIMIT ?",(ident,before,limit+1)))
            has_more=len(events)>limit
            events=events[:limit]
            next_before=events[-1]["id"] if has_more else None
            events.sort(key=lambda e:(e["at"],e["id"]))
            for e in events: e["facts"]=json.loads(e["facts"])
            return dict(row=dict(row),timeline=events,nextBefore=next_before)

    def logs(self, node, trace, event, before, limit):
        clauses=["id<?"]; args=[before]
        if node: clauses.append("node=?"); args.append(node)
        if trace: clauses.append("traceId=?"); args.append(trace)
        if event:
            clauses.append("(eventId=? OR (eventId IS NULL AND traceId IN (SELECT traceId FROM logs WHERE eventId=? AND traceId IS NOT NULL)))")
            args.extend([event,event])
        with self.connection() as db:
            return rows(db.execute("SELECT id,"+",".join(LOG_FIELDS)+" FROM logs WHERE "+" AND ".join(clauses)+" ORDER BY id DESC LIMIT ?",(*args,limit)))
