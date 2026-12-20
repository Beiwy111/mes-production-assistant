"""Read-only RabbitMQ and MES receipt monitor for the isolated local training stack."""
import argparse
import json
import time
from pathlib import Path

import pymysql
import requests

ROOT = Path(__file__).resolve().parents[2]
QUEUE = "mes.training.notifications"
TYPES = {
    "production.plan.submitted": "生产计划提交",
    "production.dispatch.created": "生产派工",
    "production.dispatch.reassigned": "重新派工",
    "production.reported": "生产报工",
    "quality.inspection.passed": "质检通过",
    "quality.inspection.submitted": "质检提交",
    "warehouse.inbound.confirmed": "成品入库",
}


def select(config, notification, sql, params):
    user, key, db = (("mes_training_notification", "notificationPassword", "mes_notifications")
                     if notification else ("mes_training_read", "readPassword", "mes_training"))
    with pymysql.connect(host="127.0.0.1", port=23306, user=user, password=config[key],
                         database=db, connect_timeout=2, read_timeout=3) as conn:
        with conn.cursor() as cursor:
            cursor.execute("START TRANSACTION READ ONLY")
            cursor.execute(sql, params)
            return cursor.fetchall()


def show(config, client):
    print("\n"+time.strftime("%H:%M:%S")+"   RabbitMQ  /  "+QUEUE)
    try:
        r = client.get("http://127.0.0.1:25673/api/queues/%2F/"+QUEUE, timeout=3, allow_redirects=False)
        r.raise_for_status()
        q = r.json()
        print(f"消费者 {q['consumers']}    待消费 {q['messages_ready']}    待确认 {q['messages_unacknowledged']}")
    except (requests.RequestException, ValueError, KeyError):
        print("RabbitMQ 管理接口未返回可用统计")
    try:
        rows = select(config, False, """
            SELECT event_id,event_type,aggregate_id,status,published_at,attempt_count
            FROM mes_event_outbox WHERE event_type IN %s
            ORDER BY created_at DESC,event_id DESC LIMIT 5""", (tuple(TYPES),))
        if not rows:
            print("暂无匹配的生产事件")
            return
        inbox = dict(select(config, True, """
            SELECT event_id,received_at FROM notification_event WHERE event_id IN %s""",
                            (tuple(row[0] for row in rows),)))
        for event, kind, number, state, published, attempts in rows:
            print(f"{TYPES[kind]}  {number}  eventId={event}")
            print(f"  发件箱 {state}  发布 {published or '—'}  重试 {attempts}  通知接收 {inbox.get(event,'尚未匹配')}")
    except pymysql.MySQLError as exc:
        print("数据库查询未完成，错误码", exc.args[0])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--once", action="store_true")
    args = parser.parse_args()
    stage = Path((ROOT/"tmp/all-training-stage.txt").read_text(encoding="utf-8-sig").strip())
    config = json.loads((stage/"stack-private.json").read_text(encoding="utf-8-sig"))
    if config["project"] != "mes-training-20261130" or config["database"] != "mes_training":
        raise SystemExit("仅支持本机 MES 实训环境")
    with requests.Session() as client:
        client.trust_env = False
        client.auth = (config["rabbitUser"], config["rabbitPassword"])
        while True:
            show(config, client)
            if args.once:
                return
            time.sleep(2)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
