"""Local training only. Publish a bounded read-only snapshot, never a Docker API."""
import argparse
import json
import os
import subprocess
import time
from collections import deque
from pathlib import Path

import pymysql
from topology_samples import business, probes
from agent_topology import agent_snapshot

PROJECT = "mes-training-20261130"


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True, timeout=15, stderr=subprocess.DEVNULL).splitlines()


def containers():
    rows = docker("ps", "-a", "--filter", "name=mes-",
                  "--format", '{{.ID}}|{{.Names}}|{{.State}}|{{.Status}}|{{.Label "com.docker.compose.project"}}|{{.Label "com.docker.compose.service"}}|{{.Label "com.docker.compose.depends_on"}}')
    result = {}
    for line in rows:
        cid, name, state, status, project, service, deps = line.split("|", 6)
        if not (project or name).startswith("mes-"):
            continue
        result[cid] = dict(name=name, project=project or "mes-standalone",
                           service=service or name, state=state, status=status,
                           depends=[d.split(":")[0] for d in deps.split(",") if d])
    running = [cid for cid, row in result.items() if row["state"] == "running"]
    if running:
        stats = docker("stats", "--no-stream", "--format", "{{.ID}}|{{.CPUPerc}}|{{.MemUsage}}|{{.MemPerc}}|{{.NetIO}}|{{.PIDs}}", *running)
        for line in stats:
            cid, cpu, mem, percent, net, pids = line.split("|")
            if cid in result:
                result[cid].update(cpu=cpu, memory=mem, percent=percent, net=net, pids=pids)
    return sorted(result.values(), key=lambda r: r["service"])


def query(config, notifications, sql):
    user, key, port = (("mes_training_notification", "notificationPassword", 23306) if notifications
                       else ("mes_training_read", "readPassword", 23307))
    with pymysql.connect(host="127.0.0.1", port=port, user=user, password=config[key],
                         connect_timeout=3, read_timeout=4, cursorclass=pymysql.cursors.DictCursor) as db:
        with db.cursor() as cur:
            cur.execute(sql)
            return cur.fetchall()


def history(stage):
    checks = stage / "checks"
    data = {}
    try:
        nginx = json.loads((checks / "task9-nginx.json").read_text(encoding="utf8"))
        if nginx["success"]:
            rr, least, ip, fail, back = nginx["cases"]
            data["nginx"] = dict(rr=rr["upstreams"], held=least["heldNode"], least=least["shortRequestNodes"],
                                 clients=[r["nodes"] for r in ip["clients"]], fail=fail["nodes"], back=back["passed"])
    except (OSError, KeyError, ValueError):
        pass
    try:
        perf = json.loads((checks / "task12-performance-comparison.json").read_text(encoding="utf8"))
        if perf["sameBusinessDataset"] and perf["businessDataUnchanged"]:
            keys = ("mode", "users", "beforeP95Ms", "afterP95Ms", "beforeRps", "afterRps",
                    "qualityBeforeP95Ms", "qualityAfterP95Ms", "errorsBefore", "errorsAfter")
            data["performance"] = [{k: row[k] for k in keys} for row in perf["comparisons"]]
    except (OSError, KeyError, ValueError):
        pass
    return data


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--stage", type=Path, required=True)
    parser.add_argument("--once", action="store_true")
    args = parser.parse_args()
    config = json.loads((args.stage / "stack-private.json").read_text(encoding="utf-8-sig"))
    if config["project"] != PROJECT or config["database"] != "mes_training":
        raise ValueError("Expected local training stack")
    folder = args.stage / "monitor-data"
    folder.mkdir(exist_ok=True)
    if os.name == "nt":
        import msvcrt
        guard = (args.stage / "checks" / "sampler.lock").open("a+b")
        try:
            msvcrt.locking(guard.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError:
            return
    lag = deque(maxlen=60)
    while True:
        sample = history(args.stage)
        try:
            rows = containers()
            sample["containers"] = [r for r in rows if r["project"] == PROJECT]
            sample["related"] = [r for r in rows if r["project"] != PROJECT]
        except (OSError, subprocess.SubprocessError, ValueError):
            pass
        sample["probes"] = probes()
        try:
            sample["agents"] = agent_snapshot(args.stage)
        except (OSError, subprocess.SubprocessError, ValueError):
            sample["agents"] = None
        try:
            sample.update(business(config))
        except (pymysql.MySQLError, ValueError, TypeError):
            if args.once:
                raise
        try:
            counts = docker("exec", PROJECT+"-file-service-1", "sh", "-c",
                            "find /var/lib/mes/uploads -type f | wc -l; find /var/lib/mes/shared -type f | wc -l")
            sample["fileCounts"] = [int(value) for value in counts]
        except (OSError, subprocess.SubprocessError, ValueError):
            pass
        try:
            rows = query(config, True, """
                SELECT event_id,UNIX_TIMESTAMP(received_at)*1000 AS received
                FROM mes_notifications.notification_event ORDER BY received_at DESC LIMIT 300""")
            sample["received"] = {r["event_id"]: int(r["received"]) for r in rows}
        except pymysql.MySQLError:
            pass
        try:
            row = query(config, False, "SHOW REPLICA STATUS")[0]
            seconds = row.get("Seconds_Behind_Source")
        except (pymysql.MySQLError, IndexError):
            seconds = None
        sample["at"] = int(time.time()*1000)
        lag.append([sample["at"], seconds])
        sample["lag"] = list(lag)
        temp = folder / "sample.tmp"
        try:
            temp.write_text(json.dumps(sample), encoding="utf8")
            temp.replace(folder / "sample.json")
        except OSError:
            if args.once:
                raise
        if args.once:
            return
        time.sleep(10)


if __name__ == "__main__":
    main()
