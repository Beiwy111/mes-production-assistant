"""Add pending MES distribution orders with traceable source batches. Default: read-only preview.

Uses existing FINISHED products/prices and the CUSTOMER role. Never changes
existing customers/orders, creates production tasks, or invents shipped stock.
Run --apply to execute the user-authorized batch in one transaction.
"""
from __future__ import annotations

import argparse
import calendar
from datetime import date, datetime, timedelta
from decimal import Decimal
import hashlib
import json
import os
from pathlib import Path
import secrets

import bcrypt
import pymysql
import yaml

ROOT = Path(__file__).resolve().parents[2]
BATCH = "NAT-20261130"
BATCH_REMARK = f"[{BATCH}] 系统生成的区域订单，未经确认不得发货。"
TODAY = date(2026, 11, 30)
CITIES = [
    ("shanghai", "上海市", "浦东新区", "云屏数字", "林清远"),
    ("guangzhou", "广州市", "天河区", "粤显商用", "陈思琪"),
    ("hangzhou", "杭州市", "滨江区", "钱塘视界", "沈嘉禾"),
    ("nanjing", "南京市", "建邺区", "金陵智显", "许文博"),
    ("suzhou", "苏州市", "工业园区", "苏城终端", "顾晓宁"),
    ("hefei", "合肥市", "蜀山区", "皖屏智联", "方启明"),
    ("fuzhou", "福州市", "鼓楼区", "榕城云屏", "郑雅雯"),
    ("xiamen", "厦门市", "思明区", "鹭岛数显", "林致远"),
    ("wuhan", "武汉市", "洪山区", "江城视界", "周子涵"),
    ("changsha", "长沙市", "岳麓区", "湘江智屏", "彭书航"),
    ("zhengzhou", "郑州市", "金水区", "中原终端", "郭明轩"),
    ("jinan", "济南市", "历下区", "泉城商显", "齐悦"),
    ("qingdao", "青岛市", "崂山区", "海岚数显", "孙嘉宁"),
    ("chengdu", "成都市", "武侯区", "蓉城云屏", "何雨桐"),
    ("chongqing", "重庆市", "渝北区", "渝屏科技", "罗嘉伟"),
    ("xian", "西安市", "雁塔区", "长安视界", "杜若晨"),
    ("kunming", "昆明市", "呈贡区", "滇池智显", "杨欣然"),
    ("guiyang", "贵阳市", "观山湖区", "黔屏数科", "陆云帆"),
    ("nanning", "南宁市", "青秀区", "邕城商显", "黄嘉仪"),
    ("tianjin", "天津市", "滨海新区", "津屏终端", "韩文昊"),
    ("shenyang", "沈阳市", "浑南区", "盛京数显", "刘思远"),
    ("haerbin", "哈尔滨市", "南岗区", "冰城云屏", "高晓彤"),
    ("wulumuqi", "乌鲁木齐市", "新市区", "天山智显", "马欣怡"),
    ("huhehaote", "呼和浩特市", "赛罕区", "青城视界", "白瑞"),
]


def connection():
    local = yaml.safe_load((ROOT / "backend/src/main/resources/application-local.yaml").read_text(encoding="utf-8")) or {}
    config = local.get("spring", {}).get("datasource", {})
    return pymysql.connect(host="localhost", user=config.get("username", "root"),
        password=config.get("password") or os.environ.get("MYSQL_PASSWORD", ""),
        database="display_manufacturing", charset="utf8mb4", autocommit=False,
        cursorclass=pymysql.cursors.DictCursor)


def fingerprint(rows):
    return hashlib.sha256(json.dumps(rows, sort_keys=True, ensure_ascii=False, default=str).encode()).hexdigest()


def build_plan(products):
    if len(products) < 8:
        raise ValueError("Expected the existing eight active monitor products; refusing replacement products")
    plan = []
    for index, (slug, city, district, alias, contact) in enumerate(CITIES):
        customer = f"{city.removesuffix('市')}{alias}有限公司"
        orders = []
        for variant in range(2):
            product = products[(index + variant * 3) % len(products)]
            quantity = 24 + (index * 13 + variant * 17) % 90
            price = Decimal(product["standard_cost"])
            if price <= 0:
                raise ValueError("Product price missing; refusing invented prices")
            # Reproducible past orders over the current six-month trend window.
            months_back = (index + variant * 2) % 6
            month = TODAY.month - months_back
            order_date = date(TODAY.year, month, min(26 + index % 5, calendar.monthrange(TODAY.year, month)[1]))
            orders.append(dict(orderNo=f"CO-NAT-20261130-{index+1:02d}-{variant+1}",
                product=product, quantity=quantity, unitPrice=price,
                amount=(price * quantity).quantize(Decimal("0.01")), orderDate=order_date,
                deliveryDate=TODAY + timedelta(days=14 + index % 10)))
        plan.append(dict(username=f"cust_nat_{slug}", customerName=customer, contact=contact, city=city,
            address=f"{city}{district}", orders=orders))
    return plan


def main():
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--apply", action="store_true")
    options = args.parse_args()
    db = connection()
    try:
        with db.cursor() as q:
            q.execute("SELECT material_id,material_code,material_name,specification,unit,standard_cost FROM material WHERE material_type='FINISHED' AND status=1 ORDER BY material_id")
            plan = build_plan(q.fetchall())
            q.execute("SELECT role_id FROM role WHERE UPPER(role_code)='CUSTOMER' AND status=1")
            roles = q.fetchall()
            if len(roles) != 1:
                raise ValueError("Expected exactly one active CUSTOMER role")
            role = roles[0]["role_id"]
            preview = dict(batch=BATCH, mode="apply" if options.apply else "preview", customers=len(plan),
                orders=sum(len(c["orders"]) for c in plan),
                orderedQty=sum(o["quantity"] for c in plan for o in c["orders"]),
                amount=str(sum(o["amount"] for c in plan for o in c["orders"])),
                cities=[c["city"] for c in plan], status="PENDING", fictional=True)
            if not options.apply:
                print(json.dumps(preview, ensure_ascii=True)); return

            q.execute("SELECT COUNT(*) n FROM customer_order WHERE order_no LIKE 'DEMO-NAT-20261130-%'")
            if q.fetchone()["n"]:
                raise ValueError("Run normalize_customer_records.py before reseeding this batch")

            # Backup fingerprints include all original fields but never serialize private
            # records/passwords to disk or stdout. No original IDs are updated/deleted.
            before = {}
            for table, pk in [("user", "user_id"), ("customer_order", "order_id"), ("customer_order_item", "order_item_id")]:
                q.execute(f"SELECT * FROM `{table}` ORDER BY `{pk}`")
                rows = q.fetchall()
                before[table] = dict(pk=pk, ids=[r[pk] for r in rows], sha256=fingerprint(rows), count=len(rows))
            inserted = dict(userIds=[], orderIds=[], itemIds=[])
            for customer in plan:
                q.execute("SELECT user_id,customer_name,shipping_address,role_id FROM user WHERE username=%s", (customer["username"],))
                user = q.fetchone()
                if user:
                    if (user["customer_name"],user["shipping_address"],user["role_id"]) != (customer["customerName"],customer["address"],role):
                        raise ValueError("Seed account collision; no existing account will be changed")
                    user_id = user["user_id"]
                else:
                    # Each account has a unique random unknown password, no default login.
                    password_hash = bcrypt.hashpw(secrets.token_bytes(32), bcrypt.gensalt()).decode()
                    q.execute("""INSERT INTO user(role_id,username,password_hash,real_name,department,customer_name,shipping_address,status)
                        VALUES(%s,%s,%s,%s,%s,%s,%s,1)""", (role,customer["username"],password_hash,
                        customer["contact"],"采购部",customer["customerName"],customer["address"]))
                    user_id = q.lastrowid; inserted["userIds"].append(user_id)
                for order in customer["orders"]:
                    q.execute("SELECT order_id,customer_name FROM customer_order WHERE order_no=%s", (order["orderNo"],))
                    existing = q.fetchone()
                    if existing:
                        if existing["customer_name"] != customer["customerName"]:
                            raise ValueError("Seed order collision; refusing existing business mutation")
                        continue
                    q.execute("""INSERT INTO customer_order(order_no,customer_name,customer_contact,order_date,
                        required_delivery_date,order_amount,audit_status,remark,created_by)
                        VALUES(%s,%s,%s,%s,%s,%s,'PENDING',%s,%s)""", (order["orderNo"],customer["customerName"],
                        customer["contact"],order["orderDate"],order["deliveryDate"],order["amount"],
                        BATCH_REMARK,user_id))
                    order_id = q.lastrowid; inserted["orderIds"].append(order_id)
                    product = order["product"]
                    q.execute("""INSERT INTO customer_order_item(order_id,material_id,product_name,specification,
                        quantity,unit,unit_price,line_amount,delivery_date,item_status)
                        VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s,'PENDING')""", (order_id,product["material_id"],
                        product["material_name"],product["specification"],order["quantity"],product["unit"],
                        order["unitPrice"],order["amount"],order["deliveryDate"]))
                    inserted["itemIds"].append(q.lastrowid)

            q.execute("""SELECT COUNT(*) n,SUM(o.order_amount) amount,SUM(i.quantity) quantity,
                SUM(o.order_amount<>i.line_amount) mismatches,SUM(o.audit_status<>'PENDING') nonPending
                FROM customer_order o JOIN customer_order_item i ON i.order_id=o.order_id
                WHERE o.order_no LIKE 'CO-NAT-20261130-%%'""")
            totals = q.fetchone()
            if totals["n"] != preview["orders"] or Decimal(totals["amount"]) != Decimal(preview["amount"]) or totals["mismatches"]:
                raise ValueError("Seed reconciliation failed; all batch inserts rolled back")
            for table, backup in before.items():
                placeholders = ",".join(["%s"] * len(backup["ids"]))
                if not placeholders: continue
                q.execute(f"SELECT * FROM `{table}` WHERE `{backup['pk']}` IN ({placeholders}) ORDER BY `{backup['pk']}`",backup["ids"])
                if fingerprint(q.fetchall()) != backup["sha256"]:
                    raise ValueError("Original business records changed; rolling back seed")
            # Foreign keys / checks remain enabled throughout this transaction.
            db.commit()
            manifest = dict(**preview, appliedAt=datetime.now().isoformat(), inserted=inserted,
                before=before, verified=totals, originalRecordsUnchanged=True)
            out = ROOT / "sql/seeds/mes-national-distribution-20261130.manifest.json"
            out.parent.mkdir(parents=True, exist_ok=True)
            # Keep the original batch manifest; idempotency checks must not erase its IDs.
            if any(inserted.values()) or not out.exists():
                out.write_text(json.dumps(manifest,ensure_ascii=False,indent=2,default=str),encoding="utf-8")
            print(json.dumps(dict(batch=BATCH,inserted={k:len(v) for k,v in inserted.items()},
                totals=totals,originalRecordsUnchanged=True),ensure_ascii=True,default=str))
    except Exception:
        db.rollback(); raise
    finally:
        db.rollback(); db.close()


if __name__ == "__main__":
    main()
