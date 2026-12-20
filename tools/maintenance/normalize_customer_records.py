"""Migrate the two known customer batches. Preview by default, never replay business actions."""
import argparse
import json
from pathlib import Path

import pymysql
from seed_mes_national_distribution import BATCH_REMARK, CITIES, connection


PLANNING = [
    ("宁波海拓信息技术有限公司", "章明哲"), ("无锡远帆商显有限公司", "钱雨薇"),
    ("佛山南越电子有限公司", "梁嘉俊"), ("东莞朗硕科技有限公司", "黎晓晴"),
    ("济南齐辉信息工程有限公司", "魏嘉诚"), ("武汉知行视听设备有限公司", "段悦"),
    ("长沙云帆教育科技有限公司", "易安然"), ("天津北辰数码有限公司", "赵晨旭"),
    ("合肥星瀚系统集成有限公司", "汪文静"), ("青岛海晟智能科技有限公司", "王志鹏"),
    ("成都蜀锦数字技术有限公司", "唐思颖"), ("苏州澄光电子有限公司", "陆景和"),
]


def planning_record(index):
    number = index + 1 if index < 4 else index - 3
    day = 26 if index < 4 else 27
    company, contact = PLANNING[index]
    return dict(customer_name=company, customer_contact=contact,
                remark=f"[PLAN-202611{day}-{number:02d}] 系统生成的排产订单，不安排发货。")


def corrections(q):
    # Match both the stable source keys and the original placeholders. Never overwrite
    # subsequently edited profiles, contacts, order notes or active login credentials.
    for index, (slug, city, district, alias, contact) in enumerate(CITIES, 1):
        company = city.removesuffix("市") + alias + "有限公司"
        legacy = "演示客户·" + company
        q.execute("SELECT user_id,username,customer_name,real_name,department,shipping_address,last_login_at "
                  "FROM user WHERE username=%s", ("demo_nat_" + slug,))
        user = q.fetchone()
        if not user:
            continue
        if (user["customer_name"] != legacy or user["real_name"] != "演示联系人·" + city
                or user["last_login_at"] or user["department"] != "全国分布演示客户"
                or user["shipping_address"] != city + district + "（全国业务分布演示区域，非实际收货地址）"):
            raise ValueError(f"Profile changed: {slug}")
        yield "user", "user_id", user, dict(username="cust_nat_" + slug, real_name=contact,
            customer_name=company, department="采购部", shipping_address=city + district)
        for variant in (1, 2):
            old = f"DEMO-NAT-20261130-{index:02d}-{variant}"
            q.execute("SELECT order_id,order_no,customer_name,customer_contact,remark FROM customer_order "
                      "WHERE order_no=%s AND created_by=%s AND audit_status='PENDING'", (old, user["user_id"]))
            row = q.fetchone()
            if (not row or row["customer_name"] != legacy or row["customer_contact"] != "演示联系人"
                    or row["remark"] != "[MES-NATIONAL-DEMO-20261130] 用户授权生成的全国分布演示订单；非真实成交。未审核，不代表已生产/发货。"):
                raise ValueError(f"Order changed: {old}")
            yield "customer_order", "order_id", row, dict(order_no=old.replace("DEMO-", "CO-"),
                customer_name=company, customer_contact=contact, remark=BATCH_REMARK)

    for index in range(len(PLANNING)):
        legacy = f"实训客户-排产验证{index+1}" if index < 4 else f"实训客户-计划派工{index-3:02d}"
        q.execute("SELECT order_id,customer_name,customer_contact,remark FROM customer_order "
                  "WHERE order_no=%s AND customer_name=%s AND customer_contact IN ('实训联系人','实训订单管理员')",
                  (f"CO20261115{index+2:03d}", legacy))
        row = q.fetchone()
        if row:
            updates = planning_record(index)
            if not row["remark"].startswith(("实训数据更新20261126-", "实训订单补充20261127-")):
                raise ValueError(f"Unrecognized source: {legacy}")
            updates["remark"] += row["remark"].partition("发货。")[2]
            yield "customer_order", "order_id", row, updates

    for table, key, phrase, new in [
        ("customer_order", "order_id", "仅用于上机作业流程演示，不安排真实发货。", "仅用于流程验收，不安排发货。"),
        ("production_plan", "plan_id", "部分报工演示。", "部分报工。"),
    ]:
        q.execute(f"SELECT {key},remark FROM {table} WHERE remark LIKE %s", ("%课程验收测试-20261114%" + phrase + "%",))
        for row in q.fetchall():
            yield table, key, row, dict(remark=row["remark"].replace(phrase, new))

    # Only the known abbreviated order, with a unique profile corroborated by other orders.
    q.execute("""SELECT o.order_id,o.customer_contact,u.real_name FROM customer_order o
        JOIN user u ON u.customer_name LIKE '深圳华创%' AND u.status=1
        WHERE o.order_no='CO20260719003' AND o.customer_name='深圳华创'
          AND COALESCE(o.customer_contact,'')='' AND u.real_name<>''
          AND EXISTS (SELECT 1 FROM customer_order x WHERE x.customer_name=u.customer_name
                      AND x.customer_contact=u.real_name)""")
    matches = q.fetchall()
    if len(matches) == 1:
        yield "customer_order", "order_id", matches[0], dict(customer_contact=matches[0]["real_name"])


def migrate(db, backup=None):
    with db.cursor() as q:
        changes = list(corrections(q))
        if not changes or backup is None:
            return len(changes)
        records = [dict(table=t, key=k, id=row[k], before={c:row[c] for c in values}, after=values)
                   for t,k,row,values in changes]
        with backup.open("x", encoding="utf8") as out:
            json.dump(records, out, ensure_ascii=False, indent=2)
        for change in records:
            fields = change["after"]
            sets = ",".join(f"`{name}`=%s" for name in fields)
            guard = " AND ".join(f"`{name}` <=> %s" for name in fields)
            q.execute(f"UPDATE `{change['table']}` SET {sets},updated_at=updated_at "
                      f"WHERE `{change['key']}`=%s AND {guard}",
                      (*fields.values(), change["id"], *change["before"].values()))
            if q.rowcount != 1:
                raise ValueError("Record changed during migration")
        q.execute("""SELECT COUNT(*) AS n FROM customer_order o JOIN user u ON u.user_id=o.created_by
                     WHERE o.order_no LIKE 'CO-NAT-20261130-%' AND o.customer_name=u.customer_name
                       AND o.customer_contact=u.real_name""")
        if any(t == "user" for t, *_ in changes) and q.fetchone()["n"] != 2 * len(CITIES):
            raise ValueError("Order and customer reconciliation failed")
        if list(corrections(q)):
            raise ValueError("Migration was not idempotent")
        return len(changes)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--training-stage", type=Path)
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--backup", type=Path, help="New private file for changed fields only")
    args = parser.parse_args()
    if args.apply and not args.backup:
        parser.error("--apply requires --backup")
    if args.training_stage:
        cfg = json.loads((args.training_stage / "stack-private.json").read_text(encoding="utf-8-sig"))
        if cfg["database"] != "mes_training" or cfg["project"] != "mes-training-20261130":
            raise ValueError("Unrecognized training stage")
        db = pymysql.connect(host="127.0.0.1", port=23306, user="mes_training_app",
            password=cfg["appPassword"], database=cfg["database"], charset="utf8mb4",
            cursorclass=pymysql.cursors.DictCursor, autocommit=False)
    else:
        db = connection()
    with db:
        count = migrate(db, args.backup if args.apply else None)
        if args.apply:
            db.commit()
        print("Applied" if args.apply else "Preview", count)


if __name__ == "__main__":
    main()
