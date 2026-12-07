"""Warehouse acceptance against an isolated Windows MES, real browsers and MySQL."""
import argparse
import asyncio
import json
import os
import re
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta
from pathlib import Path
from threading import Barrier

import pymysql
import requests
from playwright.async_api import async_playwright

BASE = 'http://127.0.0.1:28590'
WH, OTHER, QC, WORKER = 'zhou_warehouse', 'wh_audit_peer', 'chen_qc', 'han_operator'
REC = '/warehouse/reconciliation'


class Api:
    def __init__(self):
        self.headers, self.profiles = {}, {}
        for user in (WH, OTHER, QC, WORKER):
            auth = requests.post(BASE+'/api/auth/login',json={'username':user,'password':os.environ['MES_WAREHOUSE_TEST_PASSWORD']},timeout=15).json()
            assert auth['code']==200, user
            self.headers[user]={'Authorization':'Bearer '+auth['data']['token']}
            self.profiles[user]=self.call('/auth/userInfo',user=user,get=True)
        assert self.profiles[WH]['userId'] != self.profiles[OTHER]['userId']
        assert all(self.profiles[u]['roleCode']=='WAREHOUSE' for u in (WH,OTHER))

    def call(self,path,body=None,user=WH,code=200,get=False):
        res=requests.request('GET' if get else 'POST',BASE+'/api'+path,headers=self.headers.get(user,{}),
                             json=None if get else body or {},timeout=35).json()
        if code is None:return res
        assert res['code']==code,(path,res['code'],res.get('message','')[:450])
        return res.get('data')

    def action(self,user,action,payload,code=200):
        return self.call('/mes/action',dict(action=action,payload=payload),user,code)

    def detail(self,scope):
        return self.call(REC+'/detail',{'scope':scope})


async def page_for(browser,api,user):
    ctx=await browser.new_context(viewport={'width':1536,'height':1020})
    await ctx.route(re.compile(r'^https://fonts\.(?:googleapis|gstatic)\.com/'),lambda route:route.abort())
    token=api.headers[user]['Authorization'][7:]
    profile=json.dumps(dict(api.profiles[user],roleKey='warehouse'))
    await ctx.add_init_script('sessionStorage.setItem("token",'+json.dumps(token)+');sessionStorage.setItem("userInfo",'+json.dumps(profile)+');')
    page=await ctx.new_page()
    page.set_default_timeout(12000)
    return page


async def prepare_inbound(page,task,slot):
    await page.goto(BASE+'/warehouse/inbound-hub?tab=finished',wait_until='domcontentloaded')
    async with page.expect_response(lambda r:r.url.endswith('/inbound-review')) as response:
        await page.locator('tbody tr').filter(has_text=task['batchNo']).first.click()
    review=(await (await response.value).json())['data']
    assert review['allowed'] and review['inspectionNo']==task['refNo']
    await page.locator('.inbound-slot .el-select__wrapper').click()
    await page.get_by_role('option').filter(has_text=slot).first.click()
    assert await page.get_by_role('button',name='确认入库',exact=True).is_enabled()
    return review['version']


async def confirm(page):
    async with page.expect_response(lambda r:r.url.endswith('/mes/action') and r.request.post_data_json.get('action')=='confirmInbound') as response:
        await page.get_by_role('button',name='确认入库',exact=True).click()
    return await (await response.value).json()


async def receipt_browser(api,concurrent,stale,slots):
    async with async_playwright() as p:
        browser=await p.chromium.launch(executable_path=os.environ['MES_TEST_CHROMIUM'],headless=True)
        try:
            pages=await asyncio.gather(*[page_for(browser,api,u) for u in (WH,OTHER)])
            versions=await asyncio.gather(*[prepare_inbound(pg,concurrent,s) for pg,s in zip(pages,slots)])
            assert versions[0]==versions[1]
            arrived=[];ready=asyncio.Event()
            async def release_together(route):
                body=route.request.post_data_json
                if body['action']=='confirmInbound':
                    assert body['payload']['reviewVersion']==versions[0]
                    arrived.append(body['payload']['slotCode'])
                    if len(arrived)==2:ready.set()
                    await asyncio.wait_for(ready.wait(),10)
                await route.continue_()
            for pg in pages:await pg.route('**/api/mes/action',release_together)
            replies=await asyncio.gather(*[confirm(pg) for pg in pages])
            assert sorted(r['code'] for r in replies)==[200,409],[(r['code'],r['message']) for r in replies]
            winner=next(i for i,r in enumerate(replies) if r['code']==200)
            loser=1-winner
            await pages[loser].get_by_text(replies[loser]['message'],exact=True).first.wait_for()
            stale_page=await page_for(browser,api,WH)
            await prepare_inbound(stale_page,stale,slots[loser])
            api.call('/quality/inspection/close',{'inspectionId':stale['inspectionId'],'remark':'仓储验收：页面打开后撤销放行'},QC)
            denied=await confirm(stale_page)
            assert denied['code']==409 and '未放行' in denied['message'],(denied['code'],denied['message'])
            await stale_page.get_by_text(denied['message'],exact=True).first.wait_for()
            return dict(winner=(WH,OTHER)[winner],slot=slots[winner],otherSlot=slots[loser],loserMessage=replies[loser]['message'],
                        codes=[r['code'] for r in replies],closedMessage=denied['message'])
        finally:await browser.close()


async def reconciliation_browser(api,scope,source,raw_code,short_plan):
    async with async_playwright() as p:
        browser=await p.chromium.launch(executable_path=os.environ['MES_TEST_CHROMIUM'],headless=True)
        try:
            page=await page_for(browser,api,WH)
            await page.goto(BASE+'/warehouse/capacity?tab=reconcile',wait_until='domcontentloaded')
            panel=page.locator('.reconciliation')
            await panel.get_by_placeholder('完整批次号').fill(scope['batchNo'])
            async with page.expect_response(lambda r:r.url.endswith('/reconciliation/list') and r.request.post_data_json.get('batchNo')==scope['batchNo']) as req:
                await panel.get_by_role('button',name='查询库存').click()
            found=(await (await req.value).json())['data'];assert found['total']==1
            await panel.locator('tbody tr').filter(has_text=scope['batchNo']).get_by_role('button',name='核对',exact=True).click()
            dlg=page.get_by_role('dialog',name='库存核对')
            await dlg.get_by_text(source,exact=False).first.wait_for()
            await dlg.get_by_placeholder('输入实盘数量').fill('8')
            await dlg.get_by_placeholder('有差异时填写核对情况').fill('实盘八台，两台去向待核')
            await dlg.get_by_placeholder('可选，填写流水号').fill(source)
            async with page.expect_response(lambda r:r.url.endswith('/reconciliation/count')) as req:
                await dlg.get_by_role('button',name='登记实盘',exact=True).click()
            res=await req.value
            payload=res.request.post_data_json; packet=await res.json()
            assert packet['code']==200 and packet['data']['difference']==-2,packet.get('message')
            await dlg.get_by_text('待核查 · 实盘八台，两台去向待核',exact=True).wait_for()
            await page.keyboard.press('Escape')
            await panel.get_by_placeholder('完整批次号').fill('')
            await panel.locator('.el-select__wrapper').first.click()
            await page.get_by_role('option',name=re.compile(raw_code)).click()
            await panel.get_by_role('button',name='查看缺料影响').click()
            plans=page.get_by_role('dialog',name='缺料影响的生产计划')
            await plans.locator('tbody tr').filter(has_text=short_plan).wait_for()
            assert '1 个生产计划有预计缺口' in await plans.inner_text()
            return payload,packet['data']['countId']
        finally:await browser.close()


def verify(args,result):
    cfg=json.loads(args.config.read_text(encoding='utf-8-sig'))
    assert re.fullmatch(r'mes_demo_warehouse_\d+',cfg['database']) and re.fullmatch(r'wh_\d+',cfg['username'])
    tag='WH'+uuid.uuid4().hex[:7].upper()
    result.update(fixture=tag,database=cfg['database'])
    with pymysql.connect(host='127.0.0.1',port=23306,user=cfg['username'],password=cfg['password'],database=cfg['database'],autocommit=True) as db,db.cursor() as cursor:
        def rows(sql,*args):
            cursor.execute(sql,args);return list(cursor.fetchall())
        def one(sql,*args):return rows(sql,*args)[0][0]
        def insert(table,**fields):
            assert all(re.fullmatch('[a-z_]+',name) for name in [table,*fields])
            cursor.execute('INSERT INTO '+table+'('+','.join(fields)+') VALUES('+','.join(['%s']*len(fields))+')',tuple(fields.values()))
            return cursor.lastrowid
        assert rows('SELECT DATABASE(),@@port')==[(cfg['database'],23306)]
        for (grant,) in rows('SHOW GRANTS'):
            if grant.startswith('GRANT USAGE ON *.* TO '):continue
            m=re.search(r'\bON (\S+) TO ',grant)
            assert m and m[1].replace(chr(96),'').replace('\\_','_')==cfg['database']+'.*'
        # The snapshot's other warehouse account is disabled. Add a separate role-matched
        # classroom account to this disposable schema without altering any existing user.
        cursor.execute("""INSERT INTO user(username,password_hash,role_id,real_name,status)
            SELECT %s,password_hash,role_id,'仓储验收乙',1 FROM user WHERE username=%s
            AND NOT EXISTS(SELECT 1 FROM user WHERE username=%s)""",(OTHER,WH,OTHER))
        api=Api()
        opt=api.call(REC+'/options')
        raw=insert('material',material_code=tag+'-R',material_name='联查演示面板',unit='片',material_type='RAW')
        assert any(m['id']==raw and m['code']==tag+'-R' for m in api.call(REC+'/options')['materials'])
        for user,code in ((None,401),(QC,403),(WORKER,403)):
            for route in ('/list','/detail','/count','/inbound-review',f'/materials/{raw}/plans'):
                api.call(REC+route,{},user,code)
        example=rows('SELECT material_id,warehouse_code,location_code,batch_no,opening_book FROM mes_wh_opening WHERE existing_at_start=1 AND opening_book>0 AND opening_out>0 LIMIT 1')[0]
        baseline=dict(zip(('materialId','warehouseCode','locationCode','batchNo'),example[:4]))
        old=api.detail(baseline)['row']
        assert old['openingBook']==example[4] and old['bookQuantity']==old['expected'] and old['openingOut']>0
        result['checks'].append('核对副本与两名仓管身份；未登录、操作员、质检员不能访问仓储联查；启用前历史出库不重复扣减')
        today=one('SELECT CURRENT_DATE');worker=api.profiles[WORKER]['userId']
        step=one("SELECT step_id FROM process_step WHERE step_name='支架底座装配' ORDER BY step_id LIMIT 1")
        machine=insert('equipment',equipment_code=tag+'-EQ',equipment_name='仓储验收支架线',equipment_type='支架线',status='IDLE')
        def released_lot(suffix,qty):
            no=tag+'-W'+suffix
            wo=insert('work_order',work_order_no=no,material_id=7,planned_quantity=qty,completed_quantity=qty,status='PRODUCING')
            dn=tag+'-D'+suffix
            dispatch=insert('dispatch_task',dispatch_no=dn,work_order_id=wo,step_id=step,operator_id=worker,equipment_id=machine,
                            assigned_quantity=qty,completed_quantity=qty,status='PRODUCING')
            insert('work_report',report_no=tag+'-R'+suffix,work_order_id=wo,dispatch_id=dispatch,step_id=step,operator_id=worker,
                   equipment_id=machine,report_date=today,completed_quantity=qty,qualified_quantity=qty,report_status='SUBMITTED')
            inspection=api.action(WORKER,'submitToInspection',{'dispatchId':dn})
            qid=one('SELECT inspection_id FROM quality_inspection WHERE inspection_no=%s',inspection)
            api.call('/quality/inspection/pass',dict(inspectionId=qid,sampleQuantity=3,qualifiedQuantity=3,unqualifiedQuantity=0),QC)
            tasks=json.loads(one("SELECT state_json FROM mes_core_runtime_state WHERE state_key='core'"))['inboundTasks']
            return next(t for t in tasks if t.get('refNo')==inspection and t['status']=='待入库')
        concurrent,stale,revised=[released_lot(str(i),qty) for i,qty in enumerate((10,12,9),1)]
        free=lambda category:[s['slotCode'] for s in api.call('/warehouse/slots/available?category='+category,get=True)]
        race=asyncio.run(receipt_browser(api,concurrent,stale,free('FINISHED')[:2]))
        ref='ITQI'+str(concurrent['inspectionId'])
        postings=rows('SELECT t.inventory_id,t.quantity,t.location_code,u.username FROM inventory_transaction t JOIN user u ON u.user_id=t.handled_by WHERE transaction_no=%s',ref)
        assert len(postings)==1 and tuple(postings[0][1:])==(10,race['slot'],race['winner']),postings
        inv=postings[0][0]
        assert rows('SELECT quantity_on_hand,quantity_available FROM inventory WHERE batch_no=%s',concurrent['batchNo'])==[(10,10)]
        assert rows('SELECT quantity,remaining_quantity FROM inventory_barcode WHERE inventory_id=%s',inv)==[(10,10)]
        assert one('SELECT inventory_id FROM warehouse_location_slot WHERE slot_code=%s',race['slot'])==inv
        assert one('SELECT occupied FROM warehouse_location_slot WHERE slot_code=%s',race['otherSlot'])==0
        snapshots=json.loads(one("SELECT state_json FROM mes_core_runtime_state WHERE state_key='core'"))
        assert len([t for t in snapshots['inboundTasks'] if t.get('refNo')==concurrent['refNo'] and t['status']=='已入库'])==1
        assert api.action(OTHER,'confirmInbound',dict(taskId=concurrent['id'],slotCode=race['otherSlot']),None)['code']==409
        assert one('SELECT COUNT(*) FROM inventory_transaction WHERE batch_no=%s',stale['batchNo'])==0
        assert one('SELECT COUNT(*) FROM inventory WHERE batch_no=%s',stale['batchNo'])==0
        assert one('SELECT COUNT(*) FROM inventory_barcode WHERE batch_no=%s',stale['batchNo'])==0
        result.update(receipt=dict(**race,inspection=concurrent['refNo'],batch=concurrent['batchNo'],ledger=ref,quantity=10,barcodes=1),
                      closed=dict(inspection=stale['refNo'],lot=12,stock=0,postings=0,barcodes=0))
        result['checks'].append('两名仓管、两个浏览器会话、两个空库位，同时放出两次真实确认；一笔库存、一笔来源流水、一个条码。另一已打开页面遇到质检关闭，零入账')
        review=api.call(REC+'/inbound-review',dict(taskId=revised['id']))
        api.call('/quality/inspection/items/save',dict(inspectionId=revised['inspectionId'],items=[dict(itemCode='WH-FP',itemName='端口复核',standardValue='正常',measuredValue='正常',result='PASSED')]),QC)
        after=api.call(REC+'/inbound-review',dict(taskId=revised['id']))
        assert after['allowed'] and after['version']!=review['version']
        denial=api.action(WH,'confirmInbound',dict(taskId=revised['id'],slotCode=race['otherSlot'],reviewVersion=review['version']),409)
        assert one('SELECT COUNT(*) FROM inventory_transaction WHERE batch_no=%s',revised['batchNo'])==0
        result['checks'].append('质检仍合格但新增检验轮次，旧放行版本亦被拒绝，刷新能取得新版本')
        scope=dict(materialId=7,warehouseCode=one('SELECT warehouse_code FROM inventory WHERE inventory_id=%s',inv),locationCode=race['slot'],batchNo=concurrent['batchNo'])
        start=api.detail(scope)
        assert start['row']['bookQuantity']==start['row']['expected']==10 and start['row']['physical'] is None and start['flows'][0]['inspectionNo']==concurrent['refNo']
        assert start['flows'][0]['workOrderNo']==concurrent['workOrderId']
        verify_material_and_counts(api,rows,one,insert,cursor,raw,tag,today,scope,ref,result)


def verify_material_and_counts(api,rows,one,insert,cursor,raw,tag,today,finished,ref,result):
    """Use an actual procurement receipt and an actual work-order issue for a known stock pool."""
    product=insert('material',material_code=tag+'-P',material_name='联查验收显示器',unit='台',material_type='FINISHED')
    insert('bom',parent_material_id=product,child_material_id=raw,quantity=1,effective_date=today)
    insert('bom',parent_material_id=product,child_material_id=raw,quantity=99,effective_date=today-timedelta(days=8),expire_date=today-timedelta(days=1),version_no='OLD')
    def plan(suffix,qty,days,status='PUBLISHED'):
        date=today+timedelta(days=days)
        pid=insert('production_plan',plan_no=tag+'-P'+suffix,plan_name='仓储联查演示',planned_start_date=date,planned_end_date=date+timedelta(days=5),plan_status=status)
        lid=insert('production_plan_item',plan_id=pid,material_id=product,planned_quantity=qty,item_status='PENDING')
        return pid,lid
    p1,l1=plan('1',8,1); p2,l2=plan('2',10,2); plan('X',100,0,'CANCELLED')
    job=tag+'-M1'
    wid=insert('work_order',work_order_no=job,plan_id=p1,plan_item_id=l1,material_id=product,planned_quantity=8,status='RELEASED')
    task=tag+'-ISSUE'
    need=dict(id=task,materialCode=tag+'-R',workOrderId=job,materialName='联查演示面板',requiredQty=8,issuedQty=0,status='待领料')
    cursor.execute("UPDATE mes_core_runtime_state SET state_json=JSON_ARRAY_APPEND(state_json,'$.issueTasks',CAST(%s AS JSON)),state_version=state_version+1 WHERE state_key='core'",(json.dumps(need,ensure_ascii=False),))
    slots=[s['slotCode'] for s in api.call('/warehouse/slots/available?zoneCode=RM-WH',get=True)]
    assert len(slots)>2
    po=insert('purchase_order',purchase_order_no=tag+'-PO',supplier_name='实训供应商',purchase_date=today,status='APPROVED')
    insert('purchase_order_item',purchase_order_id=po,material_id=raw,quantity=14,unit='片')
    barrier=Barrier(2)
    def receive(pair):
        username,slot=pair;barrier.wait(timeout=10)
        return api.call('/warehouse/purchase/confirm-arrival',dict(purchaseOrderId=po,assignments=[dict(materialId=raw,slotCode=slot)]),username,None)
    with ThreadPoolExecutor(max_workers=2) as pool:
        responses=list(pool.map(receive,zip((WH,OTHER),slots)))
    assert sorted(r['code'] for r in responses)==[200,409],[(r['code'],r['message']) for r in responses]
    posted=rows("SELECT inventory_id,transaction_no,quantity,warehouse_code,location_code,batch_no FROM inventory_transaction WHERE related_purchase_order_id=%s",po)
    assert len(posted)==1 and posted[0][2]==14,posted
    inv,receipt,_,warehouse,slot,batch=posted[0]
    assert one('SELECT received_quantity FROM purchase_order_item WHERE purchase_order_id=%s',po)==14
    raw_scope=dict(materialId=raw,warehouseCode=warehouse,locationCode=slot,batchNo=batch)
    prior=api.detail(raw_scope)
    assert prior['row']['bookQuantity']==prior['row']['expected']==14
    # The other line fails after a valid line; the earlier stock, posting and slot must all roll back.
    rollback=insert('purchase_order',purchase_order_no=tag+'-ROLL',supplier_name='回滚验收',purchase_date=today,status='APPROVED')
    first=insert('material',material_code=tag+'-Z',material_name='到货回滚材料',material_type='RAW',unit='片')
    for mid in (first,raw):insert('purchase_order_item',purchase_order_id=rollback,material_id=mid,quantity=1,unit='片')
    body=dict(purchaseOrderId=rollback,assignments=[dict(materialId=first,slotCode=slots[2]),dict(materialId=raw,slotCode=slot)])
    assert api.call('/warehouse/purchase/confirm-arrival',body,WH,None)['code']!=200
    assert one('SELECT COUNT(*) FROM inventory_transaction WHERE related_purchase_order_id=%s',rollback)==0
    assert one('SELECT COUNT(*) FROM inventory WHERE material_id=%s',first)==0 and one('SELECT occupied FROM warehouse_location_slot WHERE slot_code=%s',slots[2])==0
    assert one('SELECT SUM(received_quantity) FROM purchase_order_item WHERE purchase_order_id=%s',rollback)==0
    assert one('SELECT status FROM purchase_order WHERE purchase_order_id=%s',rollback)=='APPROVED'
    # One purchase can repeat the same material. Receive each line's balance in its
    # selected bin, including when two lines share a bin in this receipt.
    multi=insert('purchase_order',purchase_order_no=tag+'-LINES',supplier_name='实训供应商',purchase_date=today,status='PART_RECEIVED')
    avail=[s['slotCode'] for s in api.call('/warehouse/slots/available?zoneCode=RM-WH',get=True)]
    assignments=[]
    for total,already,bin_code in [(5,3,avail[0]),(3,0,avail[0]),(4,0,avail[1])]:
        line=insert('purchase_order_item',purchase_order_id=multi,material_id=first,quantity=total,received_quantity=already,unit='片')
        assignments.append(dict(materialId=first,purchaseOrderItemId=line,slotCode=bin_code))
    api.call('/warehouse/purchase/confirm-arrival',dict(purchaseOrderId=multi,assignments=assignments))
    by_slot=dict(rows('SELECT location_code,quantity FROM inventory_transaction WHERE related_purchase_order_id=%s',multi))
    assert by_slot=={avail[0]:5,avail[1]:4}
    assert one('SELECT SUM(received_quantity) FROM purchase_order_item WHERE purchase_order_id=%s',multi)==12
    api.action(WH,'issueMaterial',dict(taskId=task,qty=3,inventoryId=inv))
    current=api.detail(raw_scope)
    assert current['row']['bookQuantity']==current['row']['expected']==11 and current['row']['outgoing']==3
    assert {(f['type'],f['quantity']) for f in current['flows']}=={('MATERIAL_OUT',3),('PURCHASE_IN',14)}
    assert any(f['purchaseOrderNo']==tag+'-PO' and f['actor'] in (WH,OTHER) for f in current['flows'])
    assert any(f['workOrderNo']==job and f['actor']==WH for f in current['flows'])
    assert api.action(WH,'issueMaterial',dict(taskId=task,qty=6,inventoryId=inv),None)['code']==409
    assert len(api.detail(raw_scope)['flows'])==2
    def observation(key,version,qty,reason='VERIFY',note='待核',source=''):
        return dict(scope=key,version=version,quantity=qty,reason=reason,note=note,transactionNo=source,requestId=str(uuid.uuid4()))
    api.call(REC+'/count',observation(raw_scope,prior['version'],14),code=409)
    # Cross-filter controls: another batch in this location and the same batch in another location.
    other=insert('inventory',material_id=raw,warehouse_code=warehouse,warehouse_name='测试仓',location_code=slot,batch_no=batch+'-ALT',
                 quantity_on_hand=50,quantity_available=50,inventory_status='FROZEN')
    insert('inventory',material_id=raw,warehouse_code=warehouse,warehouse_name='测试仓',location_code=slots[2],batch_no=batch,
           quantity_on_hand=0,quantity_available=0)
    scoped=api.call(REC+'/list',dict(**raw_scope,page=1))['rows']
    assert len(scoped)==1 and scoped[0]['bookQuantity']==11 and scoped[0]['physical'] is None
    plan_state=rows('SELECT plan_id,plan_status,updated_at FROM production_plan WHERE plan_id IN (%s,%s)',p1,p2)
    impact=api.call(REC+f'/materials/{raw}/plans')
    assert impact['available']==11 and impact['affectedPlans']==1
    assert [(r['source']['planNo'],r['source']['need'],r['covered'],r['shortage']) for r in impact['rows']]==[(tag+'-P1',5,5,0),(tag+'-P2',10,6,4)],impact['rows']
    assert plan_state==rows('SELECT plan_id,plan_status,updated_at FROM production_plan WHERE plan_id IN (%s,%s)',p1,p2)
    result.update(raw=dict(purchase=tag+'-PO',receipt=receipt,scope=raw_scope,incoming=14,issued=3,balance=11),
                  plans=dict(issuedPlan=tag+'-P1',issuedJob=job,issuedNeed=5,planned=tag+'-P2',need=10,covered=6,shortage=4,frozenExcluded=50))
    result['checks'].append('采购同单并发也只入账一次；同料多行按实际库位和未收余量过账；另一次采购后续明细失败，整单库存、槽位、采购明细和流水全部回滚')
    result['checks'].append('采购入库14片、实际领料3片、账面和流水均11片；按批次与库位隔离；过量领料和库存变化后的旧盘点均被拒')
    payload,cid=asyncio.run(reconciliation_browser(api,finished,ref,tag+'-R',tag+'-P2'))
    replay=api.call(REC+'/count',payload)
    assert replay['replayed'] and replay['countId']==cid
    api.call(REC+'/count',dict(payload,quantity=7),code=409)
    api.call(REC+'/count',payload,OTHER,409)
    view=api.detail(finished)
    assert len(view['counts'])==1 and view['counts'][0]['actor']==WH and view['row']['countDifference']==-2
    assert view['row']['bookQuantity']==view['row']['expected']==10 and len(view['flows'])==1
    api.call(REC+'/count',observation(finished,view['version'],8,source=receipt),code=400)
    api.call(REC+'/count',observation(finished,view['version'],8,note=''),code=400)
    api.call(REC+'/count',observation(finished,payload['version'],10,'MATCH',''),OTHER,409)
    blank=dict(raw_scope,locationCode=slots[2],batchNo=tag+'-EMPTY')
    empty=api.detail(blank)
    assert empty['row']['bookQuantity']==0 and empty['row']['physical'] is None
    api.call(REC+'/count',observation(blank,empty['version'],0,'MATCH',''),OTHER)
    assert api.detail(blank)['row']['physical']==0 and api.detail(blank)['row']['countedBy']==OTHER
    api.call(REC+'/detail',dict(scope=dict(blank,locationCode='MISSING-BIN')),code=400)
    before=api.detail(raw_scope)
    cursor.execute('UPDATE inventory SET quantity_on_hand=quantity_on_hand+1,quantity_available=quantity_available+1 WHERE inventory_id=%s',(inv,))
    gap=api.detail(raw_scope)
    assert gap['row']['bookQuantity']==12 and gap['row']['expected']==11 and gap['total']==2
    assert api.call(REC+'/list',dict(**raw_scope,exceptionsOnly=True))['total']==1
    # Leave the demo material available pool reproducible and model a separate unresolved legacy posting.
    cursor.execute('UPDATE inventory SET quantity_on_hand=quantity_on_hand-1,quantity_available=quantity_available-1 WHERE inventory_id=%s',(inv,))
    bad=tag+'-PENDING'
    insert('inventory_transaction',transaction_no=bad,material_id=raw,inventory_id=other,warehouse_code=warehouse,location_code=slots[2],
           batch_no=batch+'-WRONG',transaction_type='ADJUST_IN',quantity=7)
    for key in (dict(raw_scope,batchNo=batch+'-ALT'),dict(raw_scope,locationCode=slots[2],batchNo=batch+'-WRONG')):
        detail=api.detail(key); assert detail['row']['unresolved']==1 and detail['row']['incoming']==0
        assert any(f['transactionNo']==bad and f['basis']=='CONFLICT' for f in detail['flows'])
    assert api.detail(raw_scope)['row']['expected']==before['row']['expected']==11
    assert api.call(REC+'/list',dict(**finished,exceptionsOnly=True))['total']==1
    result.update(count=dict(actor=WH,id=cid,book=10,physical=8,difference=-2,related=ref,historyRows=1),unresolved=bad)
    result['checks'].append('网页登记实盘8台、当时账面10台、差额−2；关联源流水并保留盘点人；同请求重放只留一条，换人、换数量、错批次来源及过期版本被拒')
    result['checks'].append('无盘点与实盘零分开；账外实物可在真实空库位登记；构造1片无流水账差及7片归属冲突后均准确标注，未计入可信流水')
    result['checks'].append('网页及数据库对照：当前可用11片，已下达工单余需5片先覆盖，下一计划需10片仅余6片、缺4片；冻结50片、取消计划与过期BOM不参与，计划未被改写')
    verify_outbound(api,rows,one,insert,product,tag,today,result)


def verify_outbound(api,rows,one,insert,product,tag,today,result):
    stock={}
    for suffix,batch,qty in [('A','SHIP',2),('B','SHIP',4),('C','OTHER',3)]:
        loc=tag+'-'+suffix;lot=tag+'-'+batch
        inv=insert('inventory',material_id=product,warehouse_code='WH-02',warehouse_name='验收成品仓',location_code=loc,
                   batch_no=lot,quantity_on_hand=qty,quantity_available=qty)
        insert('inventory_transaction',transaction_no=tag+'-OPEN'+suffix,material_id=product,warehouse_code='WH-02',location_code=loc,
               batch_no=lot,inventory_id=inv,transaction_type='ADJUST_IN',quantity=qty,remark='验收期初入库')
        stock[suffix]=(inv,dict(materialId=product,warehouseCode='WH-02',locationCode=loc,batchNo=lot))
    order=insert('customer_order',order_no=tag+'-ORDER',customer_name='实训客户',order_date=today)
    def delivery(suffix,qty):
        no=tag+'-DEL'+suffix
        insert('delivery_order',delivery_no=no,order_id=order,customer_name='实训客户',material_id=product,
               batch_no=tag+'-SHIP',delivery_quantity=qty,delivery_date=today,delivery_status='PREPARED')
        return no
    insufficient=delivery('X',8)
    api.action(WH,'shipDelivery',dict(dlvId=insufficient),409)
    assert one('SELECT delivery_status FROM delivery_order WHERE delivery_no=%s',insufficient)=='PREPARED'
    assert [(api.detail(stock[s][1])['row']['bookQuantity']) for s in ('A','B','C')]==[2,4,3]
    shipped=delivery('1',5)
    api.action(WH,'shipDelivery',dict(dlvId=shipped))
    assert api.action(OTHER,'shipDelivery',dict(dlvId=shipped),None)['code']!=200
    assert rows("SELECT location_code,quantity FROM inventory_transaction WHERE material_id=%s AND transaction_type='SALE_OUT' ORDER BY transaction_id",product)==[(tag+'-A',2),(tag+'-B',3)]
    for s,ending in [('A',0),('B',1),('C',3)]:
        row=api.detail(stock[s][1])['row'];assert row['bookQuantity']==row['expected']==ending
    # An independent barcode scan must debit the barcode's own physical location and post
    # exactly one ledger event; an unrelated bin with the same material must not be debited.
    inv,key=stock['C'];barcode=tag+'-BC'
    insert('inventory_barcode',barcode_no=barcode,material_id=product,inventory_id=inv,batch_no=key['batchNo'],
           quantity=3,remaining_quantity=3,source_type='PRODUCT_IN')
    api.call('/warehouse/barcode/scan',dict(barcodeNo=barcode,scanType='QUERY'))
    assert api.detail(key)['total']==1
    api.call('/warehouse/barcode/scan',dict(barcodeNo=barcode,scanType='MATERIAL_OUT',quantity=1,businessNo=tag+'-SCAN'))
    row=api.detail(key)
    assert row['row']['bookQuantity']==row['row']['expected']==2 and row['total']==2
    assert one('SELECT remaining_quantity FROM inventory_barcode WHERE barcode_no=%s',barcode)==2
    assert any(f['type']=='MATERIAL_OUT' and f['actor']==WH and barcode in f['remark'] for f in row['flows'])
    assert api.call('/warehouse/barcode/scan',dict(barcodeNo=barcode,scanType='MATERIAL_OUT',quantity=3),code=None)['code']!=200
    assert api.detail(key)['total']==2
    result['checks'].append('发货只扣单据指定批次：两库位分别扣2、3，共5；指定批次不足时回滚。独立扫码出库1台时条码、库存和流水同时扣减，查询扫码零变动')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config',type=Path,required=True);parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args();report={'passed':False,'checks':[]}
    try:verify(args,report);report['passed']=True
    finally:
        args.output.parent.mkdir(parents=True,exist_ok=True)
        args.output.write_text(json.dumps(report,indent=2,ensure_ascii=False),encoding='utf8')
