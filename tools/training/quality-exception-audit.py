"""Real MES, MySQL and browser acceptance restricted to a disposable Windows quality replica."""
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

BASE='http://127.0.0.1:28490'
PREFIX='/mes/quality/exceptions'
QC,WORKER,WH='chen_qc','han_operator','zhou_warehouse'


class Api:
    def __init__(self):
        self.headers,self.profiles={},{}
        for name in (QC,WORKER,WH,'li_manager','tang_operator'):
            p=requests.post(BASE+'/api/auth/login',json={'username':name,'password':os.environ['MES_QUALITY_TEST_PASSWORD']},timeout=15).json()
            assert p['code']==200,name
            self.headers[name]={'Authorization':'Bearer '+p['data']['token']}
            self.profiles[name]=requests.get(BASE+'/api/auth/userInfo',headers=self.headers[name],timeout=15).json()['data']

    def call(self,path,body=None,user=QC,code=200,get=False):
        packet=requests.request('GET' if get else 'POST',BASE+'/api'+path,headers=self.headers.get(user,{}),
                                json=None if get else body or {},timeout=35).json()
        if code is None:return packet
        assert packet['code']==code,(path,code,packet.get('code'),packet.get('message'))
        return packet.get('data')

    def action(self,user,action,body,code=200):
        return self.call('/mes/action',{'action':action,'payload':body},user,code)

    def detail(self,id):
        return self.call(f'{PREFIX}/{id}/detail')


async def browser(api,no,batch,eq,when,repair_defect=None):
    async with async_playwright() as p:
        b=await p.chromium.launch(executable_path=os.environ.get('MES_TEST_CHROMIUM'),headless=True)
        try:
            ctx=await b.new_context(viewport={'width':1536,'height':960})
            await ctx.route(re.compile(r'^https://fonts\.(?:googleapis|gstatic)\.com/'),lambda route:route.abort())
            profile=dict(api.profiles[QC],roleKey='quality');token=api.headers[QC]['Authorization'][7:]
            await ctx.add_init_script('sessionStorage.setItem("token",'+json.dumps(token)+');sessionStorage.setItem("userInfo",'+json.dumps(json.dumps(profile))+');')
            pg=await ctx.new_page()
            if repair_defect:
                await pg.goto(BASE+'/quality/fp/defect',wait_until='domcontentloaded')
                await pg.locator('tbody tr').filter(has_text=repair_defect).first.click()
                await pg.locator('.el-form-item').filter(has_text='处置方式').locator('.el-select__wrapper').click()
                await pg.get_by_role('option',name='返工修复').click()
                await pg.get_by_placeholder(re.compile('填写已完成的返修措施')).fill('更换排线')
                await pg.get_by_role('button',name='确认处置',exact=True).click()
                box=pg.locator('.el-message-box:visible')
                async with pg.expect_response(lambda r:r.url.endswith('/nonconforming/handle')) as saved:
                    await box.locator('.el-button--primary').click()
                packet=await (await saved.value).json();assert packet['code']==200,packet.get('message')
                await pg.wait_for_url('**/quality/fp/reinspect?inspectionId=*')
                await pg.get_by_role('button',name='复检通过',exact=True).wait_for()
                assert no in await pg.locator('.qc-split-layout__side').inner_text()
                return
            await pg.goto(BASE+'/quality/fp/trace',wait_until='domcontentloaded')
            await pg.get_by_role('button',name='异常联查',exact=True).click()
            dlg=pg.get_by_role('dialog');await dlg.locator('.qe-chart, .el-table__empty-text').first.wait_for()
            for i,code in enumerate(('PRD-001',eq)):
                await dlg.locator('.el-select__wrapper').nth(i).click()
                await pg.get_by_role('option',name=re.compile(re.escape(code)+' ·')).click()
            await dlg.get_by_placeholder('输入完整批次号').fill(batch)
            await dlg.get_by_label('登记起日').fill(str(when-timedelta(days=2)))
            await dlg.get_by_label('登记止日').fill(str(when))
            async with pg.expect_response(lambda r:r.url.endswith('/exceptions/trend')) as promise:
                await dlg.get_by_role('button',name='查询趋势').click()
            trend=(await (await promise.value).json())['data'];assert trend['total']==2
            await dlg.get_by_text('2 条缺陷登记',exact=True).wait_for()
            await dlg.locator('tbody tr').filter(has_text=no).first.get_by_role('button',name='查看履历').click()
            await dlg.get_by_text('返修前后对照',exact=True).wait_for()
            assert await dlg.locator('.qe-repair').count()==2
            await dlg.locator('.qe-repair').filter(has_text='更换排线').get_by_text(re.compile('复检|不合格')).first.wait_for()
            assert '抽检 5、不合格 1' in await dlg.locator('.qe-repair').first.inner_text()
            assert '抽检 5、不合格 0' in await dlg.locator('.qe-repair').last.inner_text()
            await dlg.get_by_text('复检不通过',exact=True).wait_for()
            await dlg.get_by_text('复检通过',exact=True).wait_for()
        finally:await b.close()


def verify(args,result):
    c=json.loads(args.config.read_text(encoding='utf-8-sig'))
    assert re.fullmatch(r'mes_demo_quality_[0-9]+',c['database']) and c['username'].startswith('qc_')
    tag='QX'+uuid.uuid4().hex[:7].upper();result.update(fixture=tag,database=c['database'])
    with pymysql.connect(host='127.0.0.1',port=23306,user=c['username'],password=c['password'],database=c['database'],autocommit=True) as db,db.cursor() as q:
        def rows(sql,*values):q.execute(sql,values);return list(q.fetchall())
        def one(sql,*values):return rows(sql,*values)[0][0]
        def insert(table,**fields):
            assert all(re.fullmatch('[a-z_]+',key) for key in [table,*fields])
            q.execute('INSERT INTO '+table+'('+','.join(fields)+') VALUES('+','.join(['%s']*len(fields))+')',tuple(fields.values()));return q.lastrowid
        assert rows('SELECT DATABASE(),@@port')[0]==(c['database'],23306)
        for grant, in rows('SHOW GRANTS'):
            if grant.startswith('GRANT USAGE ON *.* TO '):continue
            scope=re.search(r'\bON (\S+) TO ',grant)
            assert scope and scope[1].replace(chr(96),'').replace('\\_','_')==c['database']+'.*'
        api=Api();qc=api.profiles[QC]['userId'];worker=api.profiles[WORKER]['userId'];today=one('SELECT CURRENT_DATE')
        probe=insert('quality_inspection',inspection_no=tag+'-OLD',material_id=1,inspector_id=qc,inspection_type='INCOMING',
                     inspection_category='RAW_MATERIAL',sample_quantity=3,batch_no=tag+'-OLD')
        old=api.detail(probe);assert old['header']['inspectionNo']==tag+'-OLD' and old['header']['lotQuantity'] is None and not old['rounds']
        for user,expected in ((None,401),(WORKER,403),(WH,403),('li_manager',403)):
            for path in ('/options','/trend',f'/{probe}/detail'):api.call(PREFIX+path,{},user,expected)
        for i,lot in enumerate((120,240)):
            qi=api.call('/quality/inspection/createIncoming',dict(materialId=i+1,batchNo=tag+'-RAW'+str(i),lotQuantity=lot,sampleQuantity=5))
            raw=api.detail(qi['inspectionId'])['header'];assert raw['lotQuantity']==lot and raw['sampleQuantity']==5 and not raw['equipmentCode']
            if i==0:
                api.call('/quality/inspection/fail',dict(inspectionId=qi['inspectionId'],sampleQuantity=5,qualifiedQuantity=4,unqualifiedQuantity=1,defectType='来料划痕',defectQuantity=1))
                original_rounds=api.detail(qi['inspectionId'])['rounds']
                api.action(QC,'deleteInspection',{'qcId':qi['inspectionNo']})
                archive=api.detail(qi['inspectionId'])
                assert archive['header']['archived'] and archive['header']['lotQuantity']==120
                assert archive['rounds'][:-1]==original_rounds and archive['rounds'][-1]['event']=='DELETED'
                hit=api.call(PREFIX+'/find',{'inspectionNo':qi['inspectionNo']})
                assert len(hit)==1 and hit[0]['id']==qi['inspectionId'] and hit[0]['live']==0
        result['checks'].append('质检权限、未知旧批量、来料批量与样本数量；删除测试原单后按完整单号查回原始判定及全部快照')

        step=one("SELECT step_id FROM process_step WHERE step_name='支架底座装配' ORDER BY step_id LIMIT 1")
        machines=[insert('equipment',equipment_code=tag+'-'+k,equipment_name='验收支架线 '+k,equipment_type='支架线',status='IDLE') for k in ('A','B')]
        def lot_fixture(suffix,mat,eq,quantity):
            wo=insert('work_order',work_order_no=tag+'-W'+suffix,material_id=mat,planned_quantity=quantity,completed_quantity=quantity,status='PRODUCING')
            dn=tag+'-D'+suffix
            di=insert('dispatch_task',dispatch_no=dn,work_order_id=wo,step_id=step,operator_id=worker,equipment_id=eq,
                      assigned_quantity=quantity,completed_quantity=quantity,status='PRODUCING')
            ri=insert('work_report',report_no=tag+'-R'+suffix,work_order_id=wo,dispatch_id=di,step_id=step,operator_id=worker,
                      equipment_id=eq,report_date=today,completed_quantity=quantity,qualified_quantity=quantity,report_status='SUBMITTED')
            return wo,dn,ri
        wo,dn,report=lot_fixture('1',7,machines[0],100)
        no=api.action(WORKER,'submitToInspection',{'dispatchId':dn})
        id,batch=rows('SELECT inspection_id,batch_no FROM quality_inspection WHERE inspection_no=%s',no)[0]
        opened=api.detail(id)['header'];assert opened['lotQuantity']==100 and opened['sampleQuantity']==0
        sibling=insert('quality_inspection',inspection_no=tag+'-OTHER-LOT',work_order_id=wo,material_id=7,inspector_id=qc,
                       batch_no=batch+'-2',inspection_category='FINISHED_PRODUCT',inspection_type='FINAL',sample_quantity=0,
                       inspection_status='PENDING',inspection_result='PENDING')
        def tasks(number):
            raw=json.loads(one("SELECT state_json FROM mes_core_runtime_state WHERE state_key='core'"))
            return [t for t in raw['inboundTasks'] if t.get('refNo')==number]
        def stock():
            return rows("SELECT transaction_no,quantity FROM inventory_transaction WHERE related_work_order_id=%s AND batch_no=%s AND transaction_type='PRODUCT_IN' ORDER BY transaction_id",wo,batch)
        def balances():
            return rows("SELECT inventory_id,quantity_on_hand FROM inventory WHERE material_id=7 AND batch_no=%s ORDER BY inventory_id",batch)
        before_balances=balances()
        def entries():
            return rows("SELECT round_id,event_type,inspection_result,sample_quantity,qualified_quantity,unqualified_quantity,remark FROM quality_inspection_round WHERE inspection_id=%s AND inspection_no=%s ORDER BY round_id",id,no)
        def measure(value,conclusion):
            api.call('/quality/inspection/items/save',dict(inspectionId=id,items=[dict(itemCode='HDMI-1',itemName='HDMI 输出',
                      standardValue='正常',measuredValue=value,result=conclusion)]))
        def fail():
            api.call('/quality/inspection/fail',dict(inspectionId=id,sampleQuantity=10,qualifiedQuantity=8,unqualifiedQuantity=2,
                     defectType='接口无信号',defectReason='HDMI端口复现无画面',defectQuantity=2,severity='GENERAL',remark='初检未通过'))
        def repair(ncid,note):
            api.call('/quality/nonconforming/handle',dict(nonconformingId=ncid,handleMethod='REWORK',remark=note))
        measure('无信号','FAILED');fail(); first=entries()
        assert first[-1][2]=='UNQUALIFIED' and tuple(map(int,first[-1][3:6]))==(10,8,2)
        first_item=rows("SELECT item_name,measured_value,result FROM quality_inspection_round_item WHERE round_id=%s",first[-1][0])
        assert first_item==[('HDMI 输出','无信号','FAILED')]
        assert not tasks(no) and not stock()
        nc1=one('SELECT nonconforming_id FROM nonconforming_product WHERE inspection_id=%s',id)
        # Emulate a real pending receipt left by an earlier release policy without touching any other task.
        stale=tag+'-STALE'
        row=dict(id=stale,status='待入库',refNo=no,inspectionId=id,quantity=8,workOrderId=tag+'-W1',batchNo=batch,productModel='PRD-001')
        q.execute("UPDATE mes_core_runtime_state SET state_json=JSON_ARRAY_APPEND(state_json,'$.inboundTasks',CAST(%s AS JSON)),state_version=state_version+1 WHERE state_key='core'",(json.dumps(row,ensure_ascii=False),))
        slot_list=api.call('/warehouse/slots/available?category=FINISHED',user=WH,get=True)
        slot=next(s['slotCode'] for s in slot_list if s.get('occupied',0) in (False,0,None))
        def barred():
            p=api.action(WH,'confirmInbound',dict(taskId=stale,slotCode=slot),None)
            assert p['code']!=200 and '未放行' in p['message'],p.get('message')
            assert not stock() and balances()==before_balances
        barred()
        api.call('/quality/inspection/pass',{'inspectionId':id},code=409)
        first_defect=one('SELECT nonconforming_no FROM nonconforming_product WHERE nonconforming_id=%s',nc1)
        asyncio.run(browser(api,no,batch,tag+'-A',today,repair_defect=first_defect))
        assert api.detail(id)['repairs'][0]['beforeId']==first[-1][0]
        assert api.detail(id)['repairs'][0]['afterId'] is None
        barred()
        measure('间歇黑屏','FAILED')
        api.call('/quality/inspection/recheckFail',dict(inspectionId=id,sampleQuantity=5,defectQuantity=1,defectType='间歇黑屏',severity='GENERAL',remark='首次返修后仍黑屏'))
        fail_round=entries()[-1]
        assert fail_round[1]=='RECHECK_FAILED' and tuple(map(int,fail_round[3:6]))==(5,4,1)
        assert all(t['id']==stale for t in tasks(no))
        barred()
        nc2=one('SELECT MAX(nonconforming_id) FROM nonconforming_product WHERE inspection_id=%s',id);assert nc1!=nc2
        repair(nc2,'更换接口模块')
        measure('稳定输出','PASSED')
        api.call('/quality/inspection/recheckPass',dict(inspectionId=id,sampleQuantity=5,remark='第二次返修后复测稳定'))
        current=api.detail(id); hdr=current['header'];links=current['repairs']
        assert (hdr['lotQuantity'],hdr['sampleQuantity'],hdr['qualified'],hdr['unqualified'],hdr['status'],hdr['releaseQuantity'])==(100,5,5,0,'PASSED',100)
        assert [(x['beforeResult'],x['afterResult']) for x in links]==[('UNQUALIFIED','UNQUALIFIED'),('UNQUALIFIED','QUALIFIED')]
        assert all(x['actor']==QC for x in links) and links[1]['beforeId']==fail_round[0]
        assert entries()[:len(first)]==first and rows("SELECT item_name,measured_value,result FROM quality_inspection_round_item WHERE round_id=%s",first[-1][0])==first_item
        snapshots=[(r['event'],r['items'][0]['measuredValue']) for r in current['rounds'] if r['event'] in ('INITIAL_DECISION','DECISION_SAVED','RECHECK_FAILED','RECHECK_PASSED')]
        assert [v for _,v in snapshots]==['无信号','间歇黑屏','稳定输出']
        pending=[t for t in tasks(no) if t['status']=='待入库'];assert len(pending)==1 and pending[0]['quantity']==100
        assert any(t['id']==stale and t['status']=='已取消' for t in tasks(no))
        assert not stock() and balances()==before_balances
        gate=Barrier(2)
        def receive(_):
            gate.wait(timeout=8)
            return api.action(WH,'confirmInbound',dict(taskId=pending[0]['id'],slotCode=slot),None)
        with ThreadPoolExecutor(max_workers=2) as pool:replies=list(pool.map(receive,range(2)))
        assert sum(x['code']==200 for x in replies)==1,[x.get('message') for x in replies]
        assert len(stock())==1 and int(stock()[0][1])==100
        assert sum(int(x[1]) for x in balances())-sum(int(x[1]) for x in before_balances)==100
        assert [(i['receiptNo'],i['quantity']) for i in api.detail(id)['receipts']]==[(stock()[0][0],100)]
        assert api.detail(sibling)['header']['status']=='PENDING'
        overlap=tag+'-QUOTA'
        insert('dispatch_task',dispatch_no=overlap,work_order_id=wo,step_id=step,operator_id=worker,assigned_quantity=10,completed_quantity=10,status='PRODUCING')
        try:
            repeated=api.action(WORKER,'submitToInspection',{'dispatchId':overlap},None)
            assert repeated['code']!=200 and '已累计提交 100' in repeated['message'],repeated.get('message')
        finally:q.execute("UPDATE dispatch_task SET status='CANCELLED' WHERE dispatch_no=%s AND work_order_id=%s",(overlap,wo))
        result.update(inspection=no,inspectionId=id,batch=batch,equipment=tag+'-A',lot=100,decisions=[dict(event=r['event'],round=r['id'],sample=r['sampleQuantity'],good=r['qualified'],bad=r['unqualified'],result=r['result']) for r in current['rounds'] if r['event'] in ('INITIAL_DECISION','DECISION_SAVED','RECHECK_FAILED','RECHECK_PASSED')],repairCount=len(links),stockReceipt=stock()[0][0],receiptQuantity=100,concurrentReceipts=[p['code'] for p in replies])
        result['checks'].append('初检失败、待复检、复检失败时旧待办均拒绝且库流水无变化；两次返修分别关联前后快照；复检通过后并发入库仅一次')

        # Date and comparison rows belong exclusively to this fixture.
        q.execute("UPDATE nonconforming_product SET registered_at=DATE_SUB(CURRENT_DATE,INTERVAL 2 DAY) WHERE nonconforming_id=%s",(nc1,))
        def comparator(suffix,mat,machine):
            other,dno,wr=lot_fixture(suffix,mat,machine,5)
            q.execute("UPDATE dispatch_task SET status='COMPLETED' WHERE dispatch_no=%s AND work_order_id=%s",(dno,other))
            qid=insert('quality_inspection',inspection_no=tag+'-C'+suffix,work_order_id=other,work_report_id=wr if machine else None,
                       material_id=mat,inspector_id=qc,batch_no=batch,inspection_category='FINISHED_PRODUCT',inspection_type='FINAL',
                       sample_quantity=2,qualified_quantity=1,unqualified_quantity=1,inspection_status='FAILED',inspection_result='UNQUALIFIED')
            insert('nonconforming_product',nonconforming_no=tag+'-N'+suffix,inspection_id=qid,work_order_id=other,material_id=mat,
                   batch_no=batch,defect_type='对照登记',quantity=1,severity='GENERAL',registered_at=today)
            return qid
        other=comparator('2',7,machines[1]); comparator('3',8,machines[0]); unknown=comparator('4',7,None)
        assert api.detail(other)['repairs']==[] and api.detail(unknown)['header']['equipmentCode'] is None
        q.execute("UPDATE quality_inspection SET inspection_status='PASSED',inspection_result='QUALIFIED',qualified_quantity=2,unqualified_quantity=0 WHERE inspection_id=%s",(unknown,))
        unproved=api.detail(unknown)['header'];assert unproved['lotQuantity'] is None and unproved['releaseQuantity']==0
        f=dict(category='FINISHED_PRODUCT',materialId=7,equipmentId=machines[0],batchNo=batch,**{'from':str(today-timedelta(days=2)),'to':str(today)})
        trend=lambda **kw:api.call(PREFIX+'/trend',dict(f,**kw))
        matched=trend(); assert matched['total']==2 and list(matched['daily'].values())==[1,0,1]
        assert len({v['defectNo'] for v in matched['rows']})==2 and {v['inspectionNo'] for v in matched['rows']}=={no}
        assert trend(equipmentId=None)['total']==4 and trend(materialId=None)['total']==3
        assert trend(equipmentId=0)['total']==1 and trend(batchNo=batch+'-different')['total']==0 and trend(category='RAW_MATERIAL')['total']==0
        asyncio.run(browser(api,no,batch,tag+'-A',today))
        result.update(trend=matched['daily'],defectTypes=matched['types'])
        result['checks'].append('真实网页组合筛选物料、设备、批次、日期，显示趋势与两次返修；同批其他设备、物料、无设备和不同类别互不混入')

        # Exercise the older MES decision route and a separately issued repair dispatch.
        w2,d2,r2=lot_fixture('5',7,machines[1],4)
        second=api.action(WORKER,'submitToInspection',{'dispatchId':d2})
        sid=one('SELECT inspection_id FROM quality_inspection WHERE inspection_no=%s',second)
        api.action(QC,'submitInspection',dict(qcId=second,payload=dict(result='不合格',sampleQty=4,qualifiedQty=3,unqualifiedQty=1,defectLocation='接口',description='独立派返修试验',severity='GENERAL')))
        assert not tasks(second)
        defect=one('SELECT nonconforming_no FROM nonconforming_product WHERE inspection_id=%s',sid)
        repair_worker='tang_operator'
        repair_no=api.action(QC,'reworkDefect',dict(defectId=defect,operatorUsername=repair_worker,remark='派返修工位处理'))
        assert api.detail(sid)['repairs'][0]['dispatchNo']==repair_no
        api.action(repair_worker,'acceptDispatch',{'dispatchId':repair_no})
        assert api.action(repair_worker,'pickAllMaterials',{'dispatchId':repair_no})['allDone']
        api.action(repair_worker,'startDispatch',{'dispatchId':repair_no})
        api.action(repair_worker,'submitReport',dict(dispatchId=repair_no,reportQty=1,requestId=tag+'-fix'))
        child=api.action(repair_worker,'submitToInspection',{'dispatchId':repair_no})
        cid=one('SELECT inspection_id FROM quality_inspection WHERE inspection_no=%s',child)
        api.call('/quality/inspection/pass',dict(inspectionId=cid,sampleQuantity=1,qualifiedQuantity=1,unqualifiedQuantity=0,remark='返修后实测通过'))
        for head in (sid,cid):
            row=api.detail(head)['repairs'][0]
            assert (row['sourceNo'],row['targetNo'],row['dispatchNo'],row['afterResult'])==(second,child,repair_no,'QUALIFIED')
        assert not tasks(second)
        assert api.detail(sid)['header']['status']=='FAILED'
        assert one('SELECT handle_status FROM nonconforming_product WHERE nonconforming_no=%s',defect)=='COMPLETED'
        result['separateRework']=dict(source=second,defect=defect,dispatch=repair_no,retest=child)
        result['checks'].append('旧质检入口判失败也不发合格部分；独立返修派工、报工、另单复检可从父子两端核对')

        legacy_source=comparator('6',7,machines[1])
        lw,ln=rows('SELECT work_order_id,nonconforming_no FROM nonconforming_product WHERE inspection_id=%s',legacy_source)[0]
        ld=insert('dispatch_task',dispatch_no=tag+'-H-D',work_order_id=lw,operator_id=worker,assigned_quantity=1,completed_quantity=1,status='COMPLETED')
        lr=insert('work_report',report_no=tag+'-H-R',dispatch_id=ld,work_order_id=lw,operator_id=worker,report_date=today,completed_quantity=1,qualified_quantity=1)
        legacy_no=tag+'-H-Q'
        legacy_child=insert('quality_inspection',inspection_no=legacy_no,work_order_id=lw,work_report_id=lr,material_id=7,inspector_id=qc,
                            batch_no=batch,inspection_category='SEMI_FINISHED',inspection_type='RECHECK',sample_quantity=1,
                            qualified_quantity=0,unqualified_quantity=1,inspection_status='RECHECK_REQUIRED',inspection_result='UNQUALIFIED')
        path_doc='$.extras."inspection:'+legacy_no+'"';path_dispatch='$.extras."dispatch:'+tag+'-H-D"'
        q.execute("UPDATE mes_core_runtime_state SET state_json=JSON_SET(state_json,%s,CAST(%s AS JSON),%s,CAST(%s AS JSON)),state_version=state_version+1 WHERE state_key='core'",
                  (path_doc,json.dumps(dict(dispatchId=tag+'-H-D',defectId=ln)),path_dispatch,json.dumps(dict(defectId=ln))))
        api.call('/quality/inspection/recheckPass',dict(inspectionId=legacy_child,sampleQuantity=1,remark='历史返修复测'))
        for source in (legacy_child,legacy_source):
            historic=api.detail(source)['repairs']
            assert len(historic)==1 and historic[0]['beforeId'] is None and historic[0]['afterResult']=='QUALIFIED'
        assert api.detail(other)['repairs']==[]
        result['checks'].append('旧系统明确的返修回执与实际报工一致时可追溯；缺少原轮次显示未知，同批其他检验不串联')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--config',type=Path,required=True);parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args();result={'passed':False,'checks':[]}
    try:verify(args,result);result['passed']=True
    finally:
        args.output.parent.mkdir(parents=True,exist_ok=True);args.output.write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf8')
