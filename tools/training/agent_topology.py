"""Bounded MES execution metadata for the local, admin-only training monitor."""
import json
import re
import subprocess
from collections import Counter, defaultdict
from pathlib import Path
from uuid import UUID

ROLES = ("ORDER", "SUPPLY", "PRODUCTION", "QUALITY", "EQUIPMENT", "AFTERSALES")
ROOT = Path(__file__).resolve().parents[2]


def bindings(stage):
    for source, path in (("training", stage / "assistant-bindings.private.json"),
                         ("local", ROOT / "backend/assistant/agents/bindings.stage5.local.json")):
        try:
            apps = json.loads(path.read_text(encoding="utf-8-sig"))["apps"]
            ids = [(source, role, str(UUID(apps[role]["app_id"]))) for role in ("SUP", *ROLES)]
            if len({row[2] for row in ids}) == len(ids):
                yield from ids
        except (OSError, ValueError, KeyError, TypeError, AttributeError):
            continue


# Only whitelisted role codes and UUID literals enter SQL. The nested agent must
# point back to this exact tool execution, including in parallel dispatch waves.
SQL = """
BEGIN READ ONLY;
SET LOCAL statement_timeout='4500ms';
WITH bound(src,role,app) AS (VALUES {bindings}),
roots AS (
 SELECT b.src, r.* FROM bound b CROSS JOIN LATERAL (
   SELECT id,app_id,created_at,finished_at,inputs::jsonb->>'run_ref' AS ref
   FROM workflow_runs WHERE app_id=b.app AND status='succeeded'
   ORDER BY created_at DESC LIMIT 1000
 ) r WHERE b.role='SUP'
), calls AS (
 SELECT r.src,r.id,r.created_at,p.node_id AS step,b.role, p.elapsed_time AS seconds
 FROM roots r JOIN workflow_node_executions p ON p.workflow_run_id=r.id AND p.app_id=r.app_id
 JOIN workflow_node_executions c ON c.workflow_run_id=r.id AND c.triggered_from_node_execution_id=p.node_execution_id
 JOIN bound b ON b.src=r.src AND c.app_id=b.app
 WHERE p.node_type='tool' AND p.status='succeeded' AND c.status='succeeded'
   AND c.node_type='agent' AND p.node_id IN ('wave1_'||b.role,'wave2_'||b.role,'wave3_'||b.role)
), tasks AS (
 SELECT b.role,w.created_at,w.finished_at,w.elapsed_time,w.inputs::jsonb->>'run_ref' AS ref,
        w.inputs::jsonb->>'task_ref' AS task
 FROM bound b JOIN workflow_runs w ON w.app_id=b.app
 WHERE b.src='local' AND b.role IN ('QUALITY','EQUIPMENT') AND w.status='succeeded'
 AND nullif(w.inputs::jsonb->>'task_ref','') IS NOT NULL
), pairs AS (
 SELECT r.id,r.created_at,e.elapsed_time AS assist,q.elapsed_time AS review
 FROM roots r JOIN tasks e ON e.ref=r.ref AND e.role='EQUIPMENT'
 JOIN tasks q ON q.ref=r.ref AND q.role='QUALITY' AND q.task<>e.task
 WHERE r.src='local' AND r.ref<>'' AND e.finished_at<=q.created_at AND q.finished_at<=r.finished_at
 AND EXISTS (SELECT 1 FROM workflow_node_executions n WHERE n.workflow_run_id=r.id
   AND n.app_id=r.app_id AND n.node_id='followup_start_http' AND n.status='succeeded'
   AND n.created_at<=e.created_at)
 AND EXISTS (SELECT 1 FROM calls c WHERE c.id=r.id AND c.role='QUALITY')
), events AS (
 SELECT * FROM calls
 UNION ALL SELECT 'local',id,created_at,'assist','EQUIPMENT',assist FROM pairs
 UNION ALL SELECT 'local',id,created_at,'review','QUALITY',review FROM pairs
)
SELECT src, dense_rank() OVER(ORDER BY created_at DESC,id),
       (extract(epoch from created_at)*1000)::bigint,step,role,round(seconds*1000)
FROM events ORDER BY 2,4,5;
COMMIT;
"""


def summarize(lines):
    runs = {}
    counts = defaultdict(Counter)
    for line in lines:
        source, rank, at, step, role, ms = line.split("|")
        if source not in ("training", "local") or role not in ROLES:
            continue
        if re.fullmatch("wave[123]_" + role, step):
            wave = int(step[4])
        elif (step, role) in (("assist", "EQUIPMENT"), ("review", "QUALITY")) and source == "local":
            wave = 4 if step == "assist" else 5
        else:
            continue
        run = runs.setdefault(rank, dict(source=source, at=int(at), calls=[]))
        call = dict(role=role, wave=wave, ms=int(ms))
        run["calls"].append(call)
        counts[source][role if wave < 4 else step] += 1
    # Keep the newest single-run example of each role, multi-wave and A2A.
    selected = {}
    for rank, run in runs.items():
        calls = run["calls"]
        calls.sort(key=lambda c: c["wave"])
        labels = {c["role"] for c in calls}
        if len(calls) > 1:
            labels.add("multi")
        if any(c["wave"] in (2, 3) for c in calls):
            labels.add("waves")
        if calls[-1]["wave"] == 5:
            labels.add("a2a")
        for label in labels:
            selected.setdefault((run["source"], label), rank)
    keep = set(selected.values())
    return dict(counts=counts, examples=[r for k, r in runs.items() if k in keep])


def agent_snapshot(stage):
    rows = list(bindings(stage))
    if not rows:
        return None
    values = ",".join("('%s','%s','%s'::uuid)" % row for row in rows)
    lines = subprocess.check_output([
        "docker", "exec", "mes-dify-local-db_postgres-1",
        "psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", "postgres", "-d", "dify",
        "-c", SQL.format(bindings=values)
    ], timeout=7, text=True, stderr=subprocess.DEVNULL)
    return summarize(lines.splitlines())
