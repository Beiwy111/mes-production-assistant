"""Read-only, allowlisted fields for the MES topology. No request bodies or user details."""
from concurrent.futures import ThreadPoolExecutor
import http.client
import time

import pymysql

# The order is associated through the plan item, receipts through both work order and batch.
# Keep each step independent to avoid multiplying reports by dispatches or inspections.
FLOW_SQL = """
WITH recent AS (
 SELECT w.work_order_id wid,w.work_order_no wo,w.planned_quantity qty,w.completed_quantity done,
        o.order_no ord,p.plan_no plan,m.material_name product,m.material_code material,
        o.created_at ordered,p.created_at planned,w.created_at issued
 FROM work_order w
 JOIN production_plan p ON w.plan_id=p.plan_id
 JOIN production_plan_item pi ON pi.plan_item_id=w.plan_item_id AND pi.plan_id=w.plan_id
 JOIN customer_order_item ci ON ci.order_item_id=pi.order_item_id
 JOIN customer_order o ON o.order_id=ci.order_id
 JOIN material m ON m.material_id=w.material_id
 ORDER BY w.work_order_id DESC LIMIT 12
), steps AS (
 SELECT wid,1 step,ord ref,ordered stamp,NULL eventType,ord aggregateNo FROM recent
 UNION ALL SELECT wid,2,plan,planned,'production.plan.submitted',plan FROM recent
 UNION ALL SELECT wid,3,wo,issued,NULL,wo FROM recent
 UNION ALL SELECT wid,4,d.dispatch_no,d.created_at,'production.dispatch.created',d.dispatch_no
   FROM recent JOIN dispatch_task d ON d.work_order_id=wid
 UNION ALL SELECT wid,5,r.report_no,r.created_at,'production.reported',r.report_no
   FROM recent JOIN work_report r ON r.work_order_id=wid
 UNION ALL SELECT wid,6,q.inspection_no,q.inspected_at,
   IF(q.inspection_status='PASSED','quality.inspection.passed','quality.inspection.submitted'),q.inspection_no
   FROM recent JOIN quality_inspection q ON q.work_order_id=wid
 UNION ALL SELECT wid,7,t.transaction_no,t.handled_at,'warehouse.inbound.confirmed',
   (SELECT IF(COUNT(*)=1,MAX(q.inspection_no),NULL) FROM quality_inspection q
      WHERE q.work_order_id=wid AND q.batch_no=t.batch_no)
   FROM recent JOIN inventory_transaction t ON t.related_work_order_id=wid AND t.transaction_type='PRODUCT_IN'
)
SELECT r.wo,r.product,r.material,r.qty,r.done,s.step,s.ref,UNIX_TIMESTAMP(s.stamp) stamp,
       CASE WHEN s.step=7 THEN (SELECT MAX(t.transaction_id) FROM inventory_transaction t
               WHERE t.transaction_no=s.ref AND t.related_work_order_id=r.wid) END receipt,
       e.event_id eventId,e.trace_id traceId,e.status,UNIX_TIMESTAMP(e.published_at) published
FROM recent r JOIN steps s ON r.wid=s.wid
LEFT JOIN mes_event_outbox e ON e.aggregate_id=s.aggregateNo AND e.event_type=s.eventType
ORDER BY r.wid DESC,s.step,s.stamp DESC,e.created_at DESC,s.ref
"""

SUMMARY_SQL = """
SELECT (SELECT COUNT(*) FROM work_order) workOrders,
       (SELECT COUNT(*) FROM customer_order) orders,
       (SELECT COUNT(*) FROM inventory) stocks,
       (SELECT COUNT(DISTINCT material_id) FROM inventory) materials,
       (SELECT COUNT(*) FROM inventory_transaction) movements,
       (SELECT COUNT(*) FROM assistant_order_draft_v2) drafts,
       (SELECT COUNT(*) FROM assistant_training_work_history) assistantRecords,
       (SELECT COUNT(*) FROM mes_event_outbox WHERE status='PUBLISHED') published,
       (SELECT COUNT(*) FROM mes_face_binding) faceBindings
"""


def business(config):
    with pymysql.connect(host="127.0.0.1", port=23306, user="mes_training_read",
                         password=config["readPassword"], database="mes_training",
                         connect_timeout=2, read_timeout=4, cursorclass=pymysql.cursors.DictCursor) as conn:
        with conn.cursor() as cur:
            cur.execute("START TRANSACTION READ ONLY")
            cur.execute(SUMMARY_SQL)
            totals = cur.fetchone()
            cur.execute(FLOW_SQL)
            flows = {}
            for row in cur.fetchall():
                flow = flows.setdefault(row["wo"], dict(order=row["wo"], product=row["product"], material=row["material"],
                                         qty=float(row["qty"]), done=float(row["done"] or 0), steps={}))
                # Present the most recent record for each stage, retaining the exact record count.
                step = flow["steps"].setdefault(row["step"], dict(
                    ref=row["ref"], receipt=row["receipt"], at=int(row["stamp"] or 0)*1000, status=row["status"],
                    eventId=row["eventId"], traceId=row["traceId"],
                    published=int(row["published"] or 0)*1000, refs=set()))
                step["refs"].add(row["ref"])
            for flow in flows.values():
                for step in flow["steps"].values():
                    step["count"] = len(step.pop("refs"))
            return dict(totals=totals, flows=list(flows.values()))


# Only local, known read endpoints. Do not follow redirects or store response bodies.
CHECKS = {
    "assistant-gateway": (28083, "/assistant-workbench/status", 401),
    "assistant-runtime": (28082, "/health", 200),
    "integration-service": (28095, "/health", 200),
    "notification-service": (28094, "/health", 200),
    "knowledge-api": (18081, "/health", 200),
    "agent-runtime": (18082, "/health", 200),
    "chat-gateway": (18083, "/assistant-workbench/status", 401),
    "vision-api": (8000, "/health", 200),
}


def check(item):
    name, (port, path, expected) = item
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=1.5)
    start = time.monotonic()
    try:
        conn.request("GET", path)
        status = conn.getresponse().status
    except (OSError, http.client.HTTPException):
        status = None
    finally:
        conn.close()
    return name, dict(port=port, code=status, reachable=status in (200,expected),
                      ms=round((time.monotonic()-start)*1000))


def probes():
    with ThreadPoolExecutor(max_workers=5) as pool:
        return dict(pool.map(check, CHECKS.items()))
