"""Exercise plan rescheduling only in a named disposable demo database on the isolated MySQL instance."""
import argparse
import hashlib
import json
import os
import re
import uuid
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import pymysql
import requests
from playwright.sync_api import sync_playwright

BASE = 'http://127.0.0.1:28190'
TABLES = ('production_plan', 'production_plan_item', 'production_plan_schedule', 'production_plan_history',
          'customer_order', 'customer_order_item', 'equipment', 'inventory', 'inventory_transaction', 'bom',
          'process_route', 'process_step', 'work_order', 'dispatch_task', 'work_report', 'quality_inspection',
          'mes_core_runtime_state')


def verify(args, result):
    cfg = json.loads(args.config.read_text(encoding='utf-8-sig'))
    if not re.fullmatch(r'mes_demo_replan_[0-9]+', cfg['database']) or not cfg['username'].startswith('pr_'):
        raise ValueError('Requires a disposable plan-reschedule database and its restricted account')
    pw = os.environ['MES_PLAN_TEST_PASSWORD']
    prefix = 'RP' + uuid.uuid4().hex[:6].upper()
    with pymysql.connect(host='127.0.0.1', port=23306, user=cfg['username'], password=cfg['password'],
                         database=cfg['database'], autocommit=True) as db, db.cursor() as q:
        def rows(sql, *params):
            q.execute(sql, params)
            return list(q.fetchall())

        def insert(table, **values):
            assert all(re.fullmatch('[a-z_]+', x) for x in [table, *values])
            q.execute('INSERT INTO ' + table + '(' + ','.join(values) + ') VALUES (' +
                      ','.join(['%s']*len(values)) + ')', tuple(values.values()))
            return q.lastrowid

        def scope(tables=TABLES):
            out = hashlib.sha256()
            for table in tables:
                q.execute('SELECT * FROM ' + table + ' ORDER BY 1')
                out.update(json.dumps(q.fetchall(), default=str, ensure_ascii=False).encode())
            return out.hexdigest()

        def api(path, body, role='li_planner', code=200):
            h = {'Authorization': 'Bearer ' + tokens[role]} if role else {}
            packet = requests.post(BASE+'/api'+path, json=body, headers=h, timeout=50).json()
            assert packet['code'] == code, (path, code, packet.get('code'), packet.get('message'))
            return packet.get('data')

        assert rows('SELECT DATABASE(),@@port')[0] == (cfg['database'], 23306)
        assert not any(re.search(r'GRANT (?!USAGE)[^;]*ON \*\.\*', g[0]) for g in rows('SHOW GRANTS'))
        tokens = {}
        for u in ('li_planner', 'li_operator'):
            login = requests.post(BASE+'/api/auth/login', json={'username': u, 'password': pw}, timeout=15).json()
            assert login['code'] == 200, u
            tokens[u] = login['data']['token']
        raw = insert('material', material_code=prefix+'-R', material_name='实训面板', material_type='RAW', unit='片')
        product = insert('material', material_code=prefix+'-P', material_name='实训显示器', material_type='FINISHED', unit='台')
        insert('bom', parent_material_id=product, child_material_id=raw, quantity=1, loss_rate=0,
                     effective_date='2026-01-01', status=1)
        stock = insert('inventory', material_id=raw, warehouse_code=prefix, warehouse_name='实训仓',
                       quantity_on_hand=0, quantity_reserved=0, quantity_available=0, inventory_status='NORMAL')
        machine_type = prefix+'-装配线'
        a = insert('equipment', equipment_code=prefix+'-A', equipment_name='实训装配线 A', equipment_type=machine_type,
                   workshop='实训一车间', status='IDLE')
        b = insert('equipment', equipment_code=prefix+'-B', equipment_name='实训并行线 B', equipment_type=prefix+'-辅助线',
                   workshop='实训二车间', status='IDLE')
        route = insert('process_route', material_id=product, route_code=prefix+'-RT', route_name='实训路线', status=1)
        step = insert('process_step', route_id=route, step_no=1, step_code=prefix+'-OP', step_name='装配',
                      standard_work_hours=1, standard_equipment_type=machine_type, status=1)

        def order_line(tag, day, count=10, order=None):
            if order is None:
                order = insert('customer_order', order_no=prefix+'-'+tag, customer_name='实训客户',
                               order_date='2027-01-01', required_delivery_date=day, audit_status='APPROVED')
            line = insert('customer_order_item', order_id=order, material_id=product, product_name='实训显示器',
                          quantity=count, unit='台', delivery_date=day, item_status='PENDING')
            return order, line

        def plan(tag, line, day, machine=a, status='DRAFT'):
            no = prefix+'-P'+tag
            # The public snapshot includes orphan historical rows. Our fixtures also need genuinely fresh identifiers.
            pid = 1+max(rows('SELECT COALESCE(MAX(plan_id),0) FROM '+t)[0][0] for t in
                        ('production_plan','production_plan_schedule','production_plan_history','production_plan_item','work_order'))
            insert('production_plan', plan_id=pid, plan_no=no, plan_name='实训计划 '+tag, source_order_id=line[0],
                         planned_start_date=day, planned_end_date=day, plan_status=status, version_no='V1')
            item = insert('production_plan_item', plan_id=pid, order_item_id=line[1], material_id=product, planned_quantity=10,
                          completed_quantity=0, planned_start_date=day, planned_end_date=day, item_status='PENDING')
            code = prefix+('-A' if machine == a else '-B')
            insert('production_plan_schedule', plan_id=pid, step_id=step, step_no=1, step_name='装配', workshop='实训车间',
                   equipment_id=machine, equipment_code=code, planned_quantity=10, planned_start=day+' 08:00:00',
                   planned_end=day+' 18:00:00', standard_hours=1, sort_no=1)
            return no, pid, item

        def endpoint(p, op):
            return '/mes/planner/reschedule/'+p[0]+'/'+op

        def preview(p, scenario):
            fingerprint = scope()
            value = api(endpoint(p, 'preview'), scenario)
            assert scope() == fingerprint, 'Preview changed persisted business data'
            return value

        def confirmation(s, v, reason):
            return {'scenario': s, 'reason': reason, 'reviewVersion': v['reviewVersion'], 'operator': 'spoofed-name',
                    'plans': [{'newEnd': '2099-12-31'}]}

        def after(p):
            return str(rows('SELECT planned_end_date FROM production_plan WHERE plan_id=%s', p[1])[0][0])

        def document(label, v):
            result['cases'].append({'case': label, 'orders': v['orders'], 'plans': v['plans'],
                                    'revision': v['reviewVersion'], 'blockers': v['blockers']})

        def audited(p, reason):
            record = rows("SELECT version_no,operator_name,reason,snapshot_json FROM production_plan_history WHERE plan_id=%s AND action_type='RESCHEDULE'", p[1])
            assert len(record)==1 and record[0][1:3]==('li_planner',reason)
            assert json.loads(record[0][3])['orders']
            return record[0][0]

        sa = plan('S1', order_line('S1','2027-02-02'), '2027-02-01')
        sb_line = order_line('S2','2027-02-07',20)
        sb = plan('S2', sb_line, '2027-02-04')
        tail = plan('TAIL', sb_line, '2027-02-08', b)
        other = plan('OTHER', order_line('OTHER','2027-02-09'), '2027-02-04', b)
        options = api(endpoint(sa,'options'), {})
        assert raw in options['planMaterials']
        q.execute('SELECT COUNT(*) FROM production_plan'); count_plans=q.fetchone()[0]
        rights = scope()
        scenario = {'type':'SHORTAGE','materialId':raw,'effectiveDate':'2027-02-01','recoveryDate':'2027-02-04'}
        for u, status in [(None,401),('li_operator',403)]:
            for op, body in [('options',{}),('preview',scenario),('confirm',{})]:
                api(endpoint(sa,op),body,role=u,code=status)
        assert scope()==rights
        unscheduled=preview(sa,{**scenario,'recoveryDate':None})
        assert not unscheduled['canConfirm'] and unscheduled['orders'][0]['newReady'] is None
        v=preview(sa,scenario)
        assert v['canConfirm'] and {x['planNo'] for x in v['plans']}=={sa[0],sb[0]}
        lines={o['orderNo']:o for o in v['orders']}
        assert (lines[prefix+'-S1']['oldReady'],lines[prefix+'-S1']['newReady'])==('2027-02-01','2027-02-04')
        assert lines[prefix+'-S2']['newReady']=='2027-02-08'
        api(endpoint(sa,'confirm'),confirmation(scenario,v,' '),code=400)
        before=scope()
        api(endpoint(sa,'confirm'),confirmation({**scenario,'recoveryDate':'2027-02-05'},v,'替换情景日期'),code=409)
        assert before==scope()
        q.execute("UPDATE equipment SET status='FAULT' WHERE equipment_id=%s",(a,))
        before=scope();api(endpoint(sa,'confirm'),confirmation(scenario,v,'设备变化'),code=409);assert scope()==before
        assert not preview(sa,scenario)['canConfirm']
        q.execute("UPDATE equipment SET status='IDLE' WHERE equipment_id=%s",(a,))
        q.execute('UPDATE inventory SET quantity_on_hand=1,quantity_available=1 WHERE inventory_id=%s',(stock,))
        before=scope();api(endpoint(sa,'confirm'),confirmation(scenario,v,'旧库存'),code=409);assert before==scope()
        q.execute("UPDATE production_plan SET version_no='V3' WHERE plan_id=%s",(sb[1],))
        before=scope();api(endpoint(sa,'confirm'),confirmation(scenario,v,'旧版本'),code=409);assert scope()==before
        fresh=preview(sa,scenario);reason='面板预计 2 月 4 日足量到货'
        # Force the second history write to fail, after the first plan has been updated in this transaction.
        trigger='rp_audit_'+prefix
        q.execute("CREATE TRIGGER "+trigger+" BEFORE INSERT ON production_plan_history FOR EACH ROW BEGIN "
                  "IF NEW.plan_id="+str(sb[1])+" AND NEW.reason='rollback-check' THEN "
                  "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated history rollback check'; END IF; END")
        try:
            before=scope();api(endpoint(sa,'confirm'),confirmation(scenario,fresh,'rollback-check'),code=500);assert scope()==before
        finally:
            q.execute("DROP TRIGGER "+trigger)
        api(endpoint(sa,'confirm'),confirmation(scenario,fresh,reason))
        assert (after(sa),after(sb),after(tail),after(other))==('2027-02-04','2027-02-05','2027-02-08','2027-02-04')
        assert (audited(sa,reason),audited(sb,reason))==('V2','V4')
        assert rows('SELECT DATE(planned_end) FROM production_plan_schedule WHERE plan_id=%s', sa[1])[0][0].isoformat()==after(sa)
        assert rows('SELECT planned_end_date FROM production_plan_item WHERE plan_id=%s', sb[1])[0][0].isoformat()==after(sb)
        api(endpoint(sa,'confirm'),confirmation(scenario,fresh,reason),code=409)
        document('缺料、同设备连带延期、拆批整单、过期版本及重复确认',fresh)

        fa_line=order_line('F1','2027-03-11')
        fa=plan('F1',fa_line,'2027-03-10')
        fb=plan('F2',order_line('F2','2027-03-15'),'2027-03-13')
        q.execute("UPDATE equipment SET status='FAULT' WHERE equipment_id=%s",(a,))
        fault={'type':'EQUIPMENT','equipmentCode':prefix+'-A','effectiveDate':'2027-03-10','recoveryDate':'2027-03-13'}
        v=preview(fa,fault)
        assert v['canConfirm'] and {x['planNo'] for x in v['plans']}=={fa[0],fb[0]}
        reason='维修预计 3 月 13 日恢复，保留设备工序顺序'
        browser_confirm(fa, prefix+'-F1', fault, reason, tokens['li_planner'])
        assert (after(fa),after(fb))==('2027-03-13','2027-03-14') and audited(fa,reason)=='V2'
        document('设备故障、生产计划网页预览及确认',v)
        q.execute("UPDATE equipment SET status='IDLE' WHERE equipment_id=%s",(a,))

        existing=plan('U1',order_line('U1','2027-04-05'),'2027-04-05')
        rush=order_line('RUSH','2027-04-06',8)
        urgent={'type':'URGENT','urgentLineId':rush[1],'effectiveDate':'2027-04-05'}
        no_parts=preview(existing,urgent)
        assert not no_parts['canConfirm'] and no_parts['insertion']['end'] is None
        q.execute('UPDATE inventory SET quantity_on_hand=1000,quantity_available=1000 WHERE inventory_id=%s',(stock,))
        orphan_id=rows('SELECT MAX(plan_id)+1 FROM production_plan')[0][0]
        insert('production_plan_schedule',plan_id=orphan_id,step_name='脱敏旧排程',planned_start='2020-01-01 08:00:00',
               planned_end='2020-01-01 18:00:00')
        urgent_v=preview(existing,urgent)
        assert urgent_v['canConfirm'] and urgent_v['insertion']['end']=='2027-04-05'
        assert {p['planNo'] for p in urgent_v['plans']}=={existing[0]}
        reason='优先交付紧急订单行'
        unchanged=scope(('customer_order','customer_order_item','inventory','equipment','work_order','dispatch_task','work_report','quality_inspection','inventory_transaction'))
        def submit(_):
            return requests.post(BASE+'/api'+endpoint(existing,'confirm'),json=confirmation(urgent,urgent_v,reason),
                                 headers={'Authorization':'Bearer '+tokens['li_planner']},timeout=60).json()
        with ThreadPoolExecutor(max_workers=2) as pool:
            responses=list(pool.map(submit,range(2)))
        assert sorted(p['code'] for p in responses)==[200,409], [(p['code'],p.get('message')) for p in responses]
        new=next(p['data']['insertedPlanNo'] for p in responses if p['code']==200)
        assert after(existing)=='2027-04-06' and audited(existing,reason)=='V2'
        assert rows("""SELECT p.plan_no,p.plan_status,p.priority,i.planned_quantity FROM production_plan p JOIN production_plan_item i
                         ON i.plan_id=p.plan_id WHERE i.order_item_id=%s""",rush[1])==[(new,'DRAFT','URGENT',8)]
        fresh_id=rows('SELECT plan_id FROM production_plan WHERE plan_no=%s',new)[0][0]
        assert fresh_id!=orphan_id and rows('SELECT step_name FROM production_plan_schedule WHERE plan_id=%s',fresh_id)==[('装配',)]
        assert unchanged==scope(('customer_order','customer_order_item','inventory','equipment','work_order','dispatch_task','work_report','quality_inspection','inventory_transaction'))
        document('紧急插单、草稿生成、并发双确认',urgent_v)
        fixed=plan('FIXED',order_line('FIXED','2027-05-06'),'2027-05-05')
        insert('work_order', work_order_no=prefix+'-W', plan_id=fixed[1], plan_item_id=fixed[2], material_id=product, planned_quantity=10, status='RELEASED')
        stop={**fault,'effectiveDate':'2027-05-05','recoveryDate':'2027-05-08'}
        protected=preview(fixed,stop)
        assert not protected['canConfirm'] and any('人工协调' in x for x in protected['blockers'])
        before=scope();api(endpoint(fixed,'confirm'),confirmation(stop,protected,'已下发'),code=409);assert scope()==before
        result.update(database=cfg['database'],fixturePrefix=prefix,insertedPlan=new,planCountBeforeFirstPreview=count_plans,
                      previewWriteCount=0, actor='li_planner', permissionCodes=[401,403], concurrentCodes=[200,409],
                      issuedWorkOrderProtected=True,staleStockRejected=True,equipmentChangeRejected=True,scenarioChangeRejected=True,atomicHistoryRollback=True,orphanScheduleIsolated=True,
                      firstPlan=sa[0], faultPlan=fa[0], urgentPlan=existing[0])


def browser_confirm(plan,order_no,scenario,reason,token):
    info=requests.get(BASE+'/api/auth/userInfo',headers={'Authorization':'Bearer '+token},timeout=15).json()['data']
    assert info['roleCode']=='PLANNER'
    info.update(roleKey='planner')
    with sync_playwright() as p:
        browser=p.chromium.launch(executable_path=os.environ.get('MES_TEST_CHROMIUM'),headless=True)
        try:
            page=browser.new_page(viewport={'width':1520,'height':960})
            page.add_init_script('sessionStorage.setItem("token",'+json.dumps(token)+');sessionStorage.setItem("userInfo",'+json.dumps(json.dumps(info))+');')
            page.goto(BASE+'/production/plan?tab=plans',wait_until='domcontentloaded')
            panel=page.locator('.el-tab-pane:visible').first
            panel.get_by_placeholder('订单号',exact=True).fill(order_no)
            panel.get_by_role('button',name='查询',exact=True).click()
            row=panel.locator('tbody tr').filter(has_text=plan[0]).first
            row.get_by_role('button',name='重排',exact=True).click()
            dlg=page.get_by_role('dialog').filter(has_text='异常重排')
            dlg.get_by_text('设备故障',exact=True).click()
            for label,value in [('异常生效日',scenario['effectiveDate']),('预计设备恢复日',scenario['recoveryDate'])]:
                field=dlg.locator('.el-form-item').filter(has_text=label).locator('input').first
                field.fill(value);field.press('Enter')
            dlg.get_by_role('button',name='预览受影响订单').click()
            dlg.get_by_text(order_no,exact=True).first.wait_for()
            assert dlg.get_by_text('2027-03-13',exact=True).count()>0
            assert dlg.get_by_role('button',name='确认重排').is_disabled()
            dlg.locator('textarea').fill(reason)
            with page.expect_response(lambda r:r.url.endswith('/confirm') and '/reschedule/' in r.url) as receipt:
                dlg.get_by_role('button',name='确认重排').click()
            packet=receipt.value.json();assert packet['code']==200 and packet['data']['confirmedBy']=='li_planner',packet.get('message')
            dlg.wait_for(state='hidden')
        finally:
            browser.close()


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--config',type=Path,required=True);ap.add_argument('--output',type=Path,required=True)
    args=ap.parse_args();result={'passed':False,'cases':[]}
    try:
        verify(args,result);result['passed']=True
    finally:
        args.output.parent.mkdir(parents=True,exist_ok=True)
        args.output.write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf8')
