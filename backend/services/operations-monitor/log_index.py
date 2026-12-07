"""Read only known MES request and projection records. Raw log lines never enter the API."""
import gzip
import json
import os
import re
from datetime import datetime, timedelta, timezone
from pathlib import Path

from history import DAY, now

TRACE = re.compile(r"[0-9a-f]{32}")
EVENT = re.compile(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
NODE = re.compile(r"[A-Za-z0-9_.-]{1,64}")
WORD = re.compile(r"[A-Za-z0-9_.-]{1,96}")
REQUEST = re.compile(r"trace=(?P<trace>[0-9a-f]{32})\s+[\w.]*RequestTraceFilter - http method=(?P<method>[A-Z]+) "
                     r"path=(?P<path>\S+) status=(?P<http>\d{3}) elapsedMs=(?P<ms>\d+) instance=(?P<node>[A-Za-z0-9_.-]+)(?: |$)")


def checked(pattern, value):
    return value if isinstance(value,str) and pattern.fullmatch(value) else None


def parse_mes(line, node, offset):
    m=REQUEST.search(line)
    if not m or m["node"]!=node:
        return None
    extra=dict(re.findall(r"(businessCode|dbServerId|forcedPrimary|atMs)=([A-Za-z0-9-]+)",line[m.end():]))
    if "atMs" in extra:
        timestamp=int(extra["atMs"])
    else:
        stamp=datetime.fromisoformat(line[:23].replace(",","."))
        timestamp=int(stamp.replace(tzinfo=timezone(timedelta(minutes=offset))).timestamp()*1000)
    code=int(extra.get("businessCode",m["http"]))
    path=m["path"].partition("?")[0]
    if not re.fullmatch(r"/[A-Za-z0-9_./%:-]{0,179}",path): path="/[other]"
    return dict(at=timestamp,node=node,action="http",level="ERROR" if code>=500 else "WARN" if code>=400 else "INFO",
        traceId=m["trace"],path=path,method=m["method"],http=int(m["http"]),code=code,
        dbServerId=int(extra["dbServerId"]) if extra.get("dbServerId","").isdigit() else None,
        forcedPrimary=int(extra["forcedPrimary"]=="true") if "forcedPrimary" in extra else None,detail=m["ms"]+" ms")


def parse_graph(line, node):
    entry=json.loads(line)
    action=entry.get("action")
    if action not in {"event","retry","invalid","broker_retry","reconcile","reconcile_retry"} or entry.get("node",node)!=node:
        return None
    details=[v for k in ("type","error") if (v:=checked(WORD,entry.get(k)))]
    for result in (entry.get("receipts") or [])[:12]:
        if isinstance(result,dict) and str(result.get("order","")).isdigit() and isinstance(result.get("changed"),bool):
            details.append("order "+str(result["order"])+(" published" if result["changed"] else " current"))
    if action=="reconcile" and str(entry.get("order","")).isdigit():
        details.append("order "+str(entry["order"])+(" published" if entry.get("changed") else " current"))
    return dict(at=int(float(entry["at"])*1000),node=node,action=action,level="WARN" if action not in ("event","reconcile") else "INFO",
                traceId=checked(TRACE,entry.get("traceId")),eventId=checked(EVENT,entry.get("event")),detail=" · ".join(details))


class LogIndex:
    def __init__(self, history, sources):
        self.history=history
        self.sources=sources

    def scan(self):
        for source in self.sources:
            active=Path(source["path"])
            if source["kind"]=="mes":
                rotated=(active.parent/"archive").glob("mes-*.log.gz")
            else:
                rotated=active.parent.glob(active.name+".[1-5]")
            for file in [active,*sorted(rotated,reverse=True)]:
                try:
                    self.read_file(source,file)
                except (OSError,EOFError):
                    # A rotation can move a file between discovery and open.
                    continue

    def read_file(self, source, file):
        stat=file.stat()
        if stat.st_mtime*1000 < now()-7*DAY: return
        compressed=file.suffix==".gz"
        stream=gzip.open(file,"rb") if compressed else file.open("rb")
        with stream:
            stat=os.fstat(stream.fileno())
            identity=f"{stat.st_dev}:{stat.st_ino or stat.st_ctime_ns}"
            src=source["node"]+":"+source["kind"]
            with self.history.connection() as db:
                old=db.execute("SELECT * FROM offsets WHERE source=? AND identity=?",(src,identity)).fetchone()
            if old and old["size"]==stat.st_size and old["mtime"]==stat.st_mtime_ns and (
                    old["pos"]==-1 or not compressed and old["pos"]==stat.st_size):
                return
            pos=old["pos"] if old and stat.st_size>=old["size"] and old["pos"]>=0 else 0
            stream.seek(pos)
            data=[]; start=pos
            while stream.tell()-start < 512*1024:
                begin=stream.tell()
                line=stream.readline(65537)
                if not line:
                    pos=-1 if compressed else begin
                    break
                if not line.endswith(b"\n"):
                    if len(line)<65537:
                        pos=begin
                        break
                    while line and not line.endswith(b"\n"):line=stream.readline(65537)
                    pos=stream.tell()
                    continue
                pos=stream.tell()
                try:
                    text=line.decode("utf-8-sig").rstrip()
                    record=parse_mes(text,source["node"],source.get("offsetMinutes",0)) if source["kind"]=="mes" else parse_graph(text,source["node"])
                    if record and now()-7*DAY<=record["at"]<=now()+60_000: data.append(record)
                except (ValueError,TypeError,KeyError,OverflowError,AttributeError):
                    continue
            self.history.record_logs(src,identity,pos,stat.st_size,stat.st_mtime_ns,data)
