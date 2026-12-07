"""Private training monitor. The MES API authorizes every browser request."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import hmac
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import threading
import time
from urllib.parse import parse_qs, urlsplit
from urllib.request import build_opener, HTTPRedirectHandler, ProxyHandler, Request
import uuid

from history import History, now, project
from log_index import EVENT, NODE, TRACE, LogIndex


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def report(event, **facts):
    print(json.dumps(dict(at=now(),event=event,**facts),ensure_ascii=False),flush=True)


def bounded(value, low, high):
    num=int(value)
    if not low<=num<=high: raise ValueError("range")
    return num


def settings(file):
    if file:
        cfg=json.loads(file.read_text(encoding="utf-8-sig"))
    else:
        cfg=dict(token=os.environ["OPS_MONITOR_TOKEN"], nodes=json.loads(os.environ["OPS_NODES"]),
                 logs=json.loads(os.getenv("OPS_LOG_SOURCES","[]")), database=os.getenv("OPS_DB","/data/operations.sqlite3"),
                 bind=os.getenv("OPS_BIND","127.0.0.1"),port=os.getenv("OPS_PORT",29095),
                 interval=os.getenv("OPS_INTERVAL_SECONDS",10),openAfter=os.getenv("OPS_OPEN_AFTER",2),
                 closeAfter=os.getenv("OPS_CLOSE_AFTER",2))
    if not re.fullmatch(r"[A-Za-z0-9_-]{32,256}",cfg["token"]): raise ValueError("private credential required")
    nodes=cfg["nodes"]
    if not 1<=len(nodes)<=16 or len({n["node"] for n in nodes})!=len(nodes): raise ValueError("unique node names required")
    for n in nodes:
        u=urlsplit(n["url"])
        if not NODE.fullmatch(n["node"]) or u.scheme!="http" or not u.hostname or u.username or u.password or u.path not in ("","/") or u.query or u.fragment:
            raise ValueError("invalid node endpoint")
    for log in cfg["logs"]:
        if log["kind"] not in ("mes","graph") or not NODE.fullmatch(log["node"]) or not Path(log["path"]).is_absolute():
            raise ValueError("invalid log source")
    cfg["interval"]=bounded(cfg.get("interval",10),1,3600)
    cfg["openAfter"]=bounded(cfg.get("openAfter",2),1,12)
    cfg["closeAfter"]=bounded(cfg.get("closeAfter",2),1,12)
    return cfg


class Collector:
    def __init__(self, cfg, db):
        self.cfg,self.db=cfg,db
        self.index=LogIndex(db,cfg["logs"])

    def fetch(self, node):
        trace=uuid.uuid4().hex
        try:
            request=Request(node["url"].rstrip("/")+"/ai-internal/training-operations/sample",
                            headers={"Authorization":"Bearer "+self.cfg["token"],"X-Trace-Id":trace})
            opener=build_opener(ProxyHandler({}),NoRedirect())
            with closing(opener.open(request,timeout=8)) as response:
                data=response.read(1_000_001)
                if len(data)>1_000_000 or response.headers.get("X-Trace-Id")!=trace: raise ValueError("invalid sample")
            snapshot=json.loads(data)
            if not isinstance(snapshot,dict) or snapshot.get("instanceId")!=node["node"]: raise ValueError("node identity mismatch")
        except (OSError,ValueError,KeyError) as exc:
            report("sample_unavailable",node=node["node"],error=type(exc).__name__)
            snapshot=None
        return node["node"],trace,snapshot

    def run(self, stop):
        cleanup=0
        with ThreadPoolExecutor(max_workers=min(8,len(self.cfg["nodes"]))) as pool:
            while not stop.is_set():
                started=time.monotonic(); at=now()
                try:
                    values=list(pool.map(self.fetch,self.cfg["nodes"]))
                    self.db.save_cycle(at,[project(at,n,t,s) for n,t,s in values])
                    self.index.scan()
                    self.db.attach_evidence()
                    if started>=cleanup:
                        self.db.prune(at)
                        cleanup=started+3600
                except Exception as exc:
                    report("collection_failed",error=type(exc).__name__)
                stop.wait(max(.1,self.cfg["interval"]-(time.monotonic()-started)))


def query(history, target):
    url=urlsplit(target)
    if len(target)>1600: raise ValueError("long query")
    raw=parse_qs(url.query,keep_blank_values=True,max_num_fields=8)
    if any(len(v)!=1 for v in raw.values()): raise ValueError("repeated query")
    args={k:v[0] for k,v in raw.items()}
    allowed={"/history":{"node","hours"},"/alerts":{"status","before","limit"},
             "/logs":{"node","traceId","eventId","before","limit"}}
    if url.path in allowed and set(args)-allowed[url.path]: raise ValueError("invalid parameter")
    node=args.get("node")
    if node and not NODE.fullmatch(node): raise ValueError("node")
    before=bounded(args.get("before",2**63-1),1,2**63-1)
    limit=bounded(args.get("limit",50),1,200)
    if url.path=="/history":
        return history.overview(bounded(args.get("hours",24),1,168),node)
    if url.path=="/alerts":
        status=args.get("status","ALL")
        if status not in ("ALL","ACTIVE","RESOLVED"): raise ValueError("status")
        return history.alerts(status,before,limit)
    if re.fullmatch(r"/alerts/[1-9][0-9]{0,17}",url.path):
        if set(args)-{"before","limit"}: raise ValueError("invalid timeline query")
        return history.incident(int(url.path.rsplit("/",1)[1]),before,limit)
    if url.path=="/logs":
        trace,event=args.get("traceId"),args.get("eventId")
        if (trace and not TRACE.fullmatch(trace)) or (event and not EVENT.fullmatch(event)): raise ValueError("correlation")
        return history.logs(node,trace,event,before,limit)
    return None


def handler(cfg, history):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*args):
            pass

        def do_GET(self):
            if not hmac.compare_digest(self.headers.get("Authorization","").encode(),("Bearer "+cfg["token"]).encode()):
                self.send_error(401);return
            try:
                data=query(history,self.path)
            except (ValueError,OverflowError):
                self.send_error(400);return
            except Exception as exc:
                report("history_read_failed",error=type(exc).__name__)
                self.send_error(503);return
            if data is None:
                self.send_error(404);return
            body=json.dumps(data,ensure_ascii=False,separators=(",",":"),allow_nan=False).encode()
            self.send_response(200)
            self.send_header("Content-Type","application/json; charset=utf-8")
            self.send_header("Cache-Control","no-store")
            self.send_header("Content-Length",str(len(body)))
            self.end_headers()
            self.wfile.write(body)
    return Handler


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config",type=Path,help="Private native deployment settings")
    cfg=settings(parser.parse_args().config)
    db_path=Path(cfg["database"]);db_path.parent.mkdir(parents=True,exist_ok=True)
    history=History(db_path,cfg["interval"],cfg["openAfter"],cfg["closeAfter"])
    server=ThreadingHTTPServer((cfg.get("bind","127.0.0.1"),int(cfg.get("port",29095))),handler(cfg,history))
    stop=threading.Event()
    worker=threading.Thread(target=Collector(cfg,history).run,args=(stop,),name="ops-collector",daemon=True)
    worker.start()
    try:
        server.serve_forever()
    finally:
        stop.set();server.server_close();worker.join(timeout=10)


if __name__=="__main__":
    main()
