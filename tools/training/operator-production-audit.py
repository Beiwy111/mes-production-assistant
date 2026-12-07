"""Windows browser/MySQL acceptance for the disposable operator production replica only."""
import argparse
import asyncio
import json
import os
import re
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta
from pathlib import Path
from threading import Barrier

import pymysql
import requests
from playwright.async_api import async_playwright


BASE = 'http://127.0.0.1:28390'
STAGES = [('li_operator','主板装配'),('huang_operator','电源板装配'),('yang_operator','接口板装配'),
          ('zhao_operator','显示屏加工'),('wang_operator','面板贴附'),('gu_operator','外壳装配'),
          ('sun_operator','整机组装'),('han_operator','支架底座装配')]
MANAGER = 'li_manager'
DEVICE = 'zhou_device'


class Api:
    def __init__(self):
        self.headers,self.profiles={},{}
        for user in [*(name for name,_ in STAGES),MANAGER,DEVICE,'chen_qc']:
            packet=requests.post(BASE+'/api/auth/login',json={'username':user,'password':os.environ['MES_OPERATOR_TEST_PASSWORD']},timeout=20).json()
            assert packet['code']==200,user
            self.headers[user]={'Authorization':'Bearer '+packet['data']['token']}
            self.profiles[user]=requests.get(BASE+'/api/auth/userInfo',headers=self.headers[user],timeout=15).json()['data']

    def action(self,user,verb,fields=None,code=200):
        packet=requests.post(BASE+'/api/mes/action',headers=self.headers.get(user,{}),
                             json={'action':verb,'payload':fields or {}},timeout=30).json()
        if code is None:return packet
        assert packet['code']==code,(verb,code,packet.get('code'),packet.get('message'))
        return packet.get('data')

    def detail(self,user,no):
        return self.action(user,'productionTimeDetail',{'dispatchId':no})


async def with_browser(api,user,no,mode,expected_end=None,station='motherboard'):
    async with async_playwright() as p:
        browser=await p.chromium.launch(executable_path=os.environ.get('MES_TEST_CHROMIUM'),headless=True)
        try:
            ctx=await browser.new_context(viewport={'width':1512,'height':960})
            await ctx.route(re.compile(r'^https://fonts\.(?:googleapis|gstatic)\.com/'),lambda route:route.abort())
            profile=dict(api.profiles[user],roleKey='manager' if user==MANAGER else 'operator')
            token=api.headers[user]['Authorization'][7:]
            await ctx.add_init_script('sessionStorage.setItem("token",'+json.dumps(token)+');sessionStorage.setItem("userInfo",'+json.dumps(json.dumps(profile))+');')
            page=await ctx.new_page()
            if mode in ('stop','manager'):
                path='/production/dispatch' if mode=='manager' else '/production/my-dispatch'
                await page.goto(BASE+path,wait_until='domcontentloaded')
                if mode=='manager':await page.get_by_placeholder('派工单号 / 工单号').fill(no)
                row=page.locator('tbody tr').filter(has_text=no).first
                await row.get_by_role('button',name='停复工记录').click()
            else:
                await page.goto(BASE+'/production/report?stage='+station+'&dispatch='+no,wait_until='domcontentloaded')
            panel=page.locator('.work-time')
            await panel.get_by_text('已报有效工时',exact=False).first.wait_for()
            def response(verb):
                return lambda r:r.url.endswith('/mes/action') and r.request.post_data_json.get('action')==verb
            if mode=='lost-receipt':
                form=page.locator('.opwb__form')
                await form.get_by_role('spinbutton').fill('3')
                committed=asyncio.Event(); original={}
                async def drop_only_reply(route):
                    fields=route.request.post_data_json
                    if fields.get('action')!='submitReport':return await route.continue_()
                    packet=await (await route.fetch()).json()
                    original.update(packet=packet,request=fields['payload'])
                    await route.abort()
                    committed.set()
                await page.route('**/api/mes/action',drop_only_reply)
                await form.get_by_role('button',name='提交报工',exact=True).click()
                await asyncio.wait_for(committed.wait(),15)
                assert original['packet']['code']==200,original['packet'].get('message')
                await page.unroute('**/api/mes/action',drop_only_reply)
                await page.reload(wait_until='domcontentloaded')
                await panel.get_by_text('已报有效工时',exact=False).first.wait_for()
                assert await form.get_by_role('spinbutton').input_value()=='3'
                async with page.expect_response(response('submitReport')) as second:
                    await form.get_by_role('button',name='提交报工',exact=True).click()
                http=await second.value; replay=await http.json()
                assert replay['data']['replayed'] and replay['data']['id']==original['packet']['data']['id']
                assert http.request.post_data_json['payload']['requestId']==original['request']['requestId']
                return replay['data']['id']
            if mode=='manager':
                assert not await panel.get_by_role('button',name='上报并停工').count()
                await panel.locator('summary').click()
                for value in ('供电模块离线','更换模块并复测通过','45 分钟','15 分钟'):
                    await panel.get_by_text(value,exact=False).first.wait_for()
                return
            if mode=='stop':
                await panel.locator('.el-select__wrapper').click()
                await page.get_by_role('option',name='设备故障',exact=True).click()
                await panel.get_by_placeholder('填写停工原因').fill('供电模块离线')
                button=panel.get_by_role('button',name='上报并停工');verb='stopProduction'
            elif mode=='resume':
                await panel.get_by_placeholder('填写恢复条件或处理结果').fill('更换模块并复测通过')
                button=panel.get_by_role('button',name='确认复工');verb='resumeProduction'
            else:
                form=page.locator('.opwb__form')
                await form.get_by_role('spinbutton').fill('7')
                end=form.get_by_placeholder('留空取提交时间')
                await end.fill(expected_end)
                await end.press('Enter')
                await form.locator('.opwb__form-hd').click()
                button=form.get_by_role('button',name='提交报工',exact=True);verb='submitReport'
            async with page.expect_response(response(verb)) as reply:
                await button.click()
            http=await reply.value
            packet=await http.json()
            assert packet['code']==200,(mode,packet.get('message'),http.request.post_data_json['payload'])
            if mode=='stop':
                await panel.get_by_text('停工中',exact=True).wait_for()
            if mode=='resume':
                await panel.get_by_text('无未恢复停工',exact=True).wait_for()
            return http.request.post_data_json['payload'],packet['data']
        finally:
            await browser.close()


def verify(args,result):
    cfg=json.loads(args.config.read_text(encoding='utf-8-sig'))
    assert re.fullmatch(r'mes_demo_operator_[0-9]+',cfg['database']) and cfg['username'].startswith('op_')
    tag='OT'+uuid.uuid4().hex[:7].upper()
    result.update(database=cfg['database'],workOrder=tag+'-W')
    with pymysql.connect(host='127.0.0.1',port=23306,user=cfg['username'],password=cfg['password'],database=cfg['database'],autocommit=True) as db,db.cursor() as q:
        def rows(sql,*vals):
            q.execute(sql,vals);return list(q.fetchall())
        def one(sql,*vals):return rows(sql,*vals)[0][0]
        def insert(table,**values):
            assert all(re.fullmatch('[a-z_]+',n) for n in [table,*values])
            q.execute('INSERT INTO '+table+'('+','.join(values)+') VALUES('+','.join(['%s']*len(values))+')',tuple(values.values()))
            return q.lastrowid
        assert rows('SELECT DATABASE(),@@port')[0]==(cfg['database'],23306)
        for grant, in rows('SHOW GRANTS'):
            if grant.startswith('GRANT USAGE ON *.* TO '):continue
            scope=re.search(r'\bON (\S+) TO ',grant)
            assert scope and scope[1].replace(chr(96),'').replace('\\_','_')==cfg['database']+'.*'
        api=Api()
        plan=insert('production_plan',plan_no=tag+'-P',plan_name='操作员生产独立验收',planned_start_date='2026-12-01',planned_end_date='2026-12-20',plan_status='EXECUTING')
        def order(no):
            return insert('work_order',work_order_no=no,plan_id=plan,material_id=7,route_id=1,planned_quantity=10,status='RELEASED')
        uid={u:api.profiles[u]['userId'] for u,_ in STAGES}
        probe=order(tag+'-PROBE-W')
        insert('dispatch_task',dispatch_no=tag+'-PROBE',work_order_id=probe,operator_id=uid['li_operator'],assigned_quantity=1,status='CANCELLED')
        assert api.detail(MANAGER,tag+'-PROBE')['workOrderNo']==tag+'-PROBE-W'
        work=order(tag+'-W')
        original=rows("""SELECT d.dispatch_id,d.status,d.updated_at FROM dispatch_task d JOIN work_order w ON w.work_order_id=d.work_order_id
                         WHERE d.operator_id IN %s AND d.status IN ('ACCEPTED','PRODUCING','RUNNING')
                         AND w.status NOT IN ('CANCELLED','CLOSED','COMPLETED')""",tuple(uid.values()))
        tasks=[];machines=[];stamp=lambda t:t.strftime('%Y-%m-%d %H:%M:%S')
        try:
            for ident,_,ut in original:q.execute("UPDATE dispatch_task SET status='CANCELLED',updated_at=%s WHERE dispatch_id=%s",(ut,ident))
            for i,(actor,step) in enumerate(STAGES):
                typ=one("SELECT standard_equipment_type FROM process_step WHERE step_name=%s ORDER BY step_id LIMIT 1",step)
                code=tag+'-M'+str(i+1);machines.append(code)
                insert('equipment',equipment_code=code,equipment_name=code,equipment_type=typ,status='IDLE')
                task=api.action(MANAGER,'createDispatch',dict(workOrderId=tag+'-W',processStep=step,operator=actor,equipmentCode=code,equipment=code,planQty=10))
                tasks.append(task['id'])
            result['dispatches']=tasks
            worker=STAGES[0][0];main=tasks[0]
            def start(user,no):
                payload={'dispatchId':no}
                api.action(user,'acceptDispatch',payload)
                assert api.action(user,'pickAllMaterials',payload)['allDone']
                api.action(user,'startDispatch',payload)
            def note(no,version,key,reason,category=None):
                fields=dict(dispatchId=no,version=version,requestId=tag+'-'+key,reason=reason)
                if category:fields['category']=category
                return fields
            start(worker,main)
            t_end=one('SELECT NOW()').replace(microsecond=0)-timedelta(seconds=2)
            t0=t_end-timedelta(hours=1); t20=t0+timedelta(minutes=20); t35=t0+timedelta(minutes=35)
            # Compress the classroom clock by moving only this fixture's timestamps. No system clock is changed.
            q.execute("UPDATE mes_dispatch_work_event SET occurred_at=%s WHERE dispatch_no=%s AND kind='START'",(t0,main))
            first=dict(dispatchId=main,requestId=tag+'-report1',reportQty=3,startTime=stamp(t0),endTime=stamp(t20))
            initial=api.action(worker,'submitReport',first)
            duplicate=dict(first,requestId=tag+'-overlap')
            api.action(worker,'submitReport',duplicate,409)
            q.execute('UPDATE dispatch_task SET completed_quantity=4 WHERE dispatch_no=%s',(main,))
            try:
                mismatch=api.detail(MANAGER,main)
                assert not mismatch['quantitiesMatch'] and (mismatch['stageReported'],mismatch['stageRecorded'])==(3,4)
                api.action(worker,'submitReport',dict(dispatchId=main,reportQty=1,requestId=tag+'-mismatch'),409)
            finally:q.execute('UPDATE dispatch_task SET completed_quantity=3 WHERE dispatch_no=%s',(main,))
            for u,code in ((None,401),(STAGES[1][0],403),('chen_qc',403)):
                api.action(u,'productionTimeDetail',{'dispatchId':main},code)
                api.action(u,'stopProduction',note(main,0,'forged','越权测试','MATERIAL'),code)
            api.action(MANAGER,'stopProduction',note(main,0,'role','主管只读','PROCESS'),403)
            stop_body,_=asyncio.run(with_browser(api,worker,main,'stop'))
            stop=api.detail(worker,main)['openStop'];assert stop['actor']==worker and stop['alarmStatus']=='OPEN'
            assert api.action(worker,'stopProduction',stop_body)['replayed']
            api.action(worker,'stopProduction',dict(stop_body,reason='其他'),409)
            assert api.action(worker,'submitReport',first)['id']==initial['id']
            api.action(worker,'submitReport',dict(dispatchId=main,reportQty=1,requestId=tag+'-paused'),409)
            state=api.detail(MANAGER,main);assert state['paused'] and state['blockedByEquipment'] and state['stageReported']==3
            def snapshot_task():
                pkt=requests.get(BASE+'/api/mes/snapshot',headers=api.headers[MANAGER],timeout=20).json()
                return next(r for r in pkt['data']['dispatches'] if r['id']==main)
            assert snapshot_task()['productionPaused']
            linked=rows('SELECT a.alarm_type,d.dispatch_no,e.equipment_code FROM andon_alarm a JOIN dispatch_task d ON d.dispatch_id=a.dispatch_id JOIN equipment e ON e.equipment_id=a.equipment_id WHERE a.alarm_no=%s',stop['alarm'])
            assert linked==[('EQUIPMENT',main,machines[0])]
            assert one('SELECT status FROM equipment WHERE equipment_code=%s',machines[0])=='FAULT'
            api.action(worker,'resumeProduction',note(main,state['version'],'blocked','设备未恢复'),409)
            api.action(DEVICE,'handleAlarm',dict(alarmId=stop['alarm'],action='close',handleResult='已复测'))
            api.action(worker,'resumeProduction',note(main,state['version'],'still-fault','设备仍故障'),409)
            api.action(DEVICE,'updateEquipment',dict(eqId=machines[0],payload={'status':'空闲'}))
            resume_body,_=asyncio.run(with_browser(api,worker,main,'resume'))
            assert api.action(worker,'resumeProduction',resume_body)['replayed']
            assert not snapshot_task().get('productionPaused')
            q.execute("UPDATE mes_dispatch_work_event SET occurred_at=CASE kind WHEN 'STOP' THEN %s ELSE %s END WHERE dispatch_no=%s AND kind IN ('STOP','RESUME')",(t20,t35,main))
            q.execute("UPDATE andon_alarm SET reported_at=%s,created_at=%s,closed_at=%s,updated_at=%s WHERE alarm_no=%s",(t20,t20,t35,t35,stop['alarm']))
            report_body,receipt=asyncio.run(with_browser(api,worker,main,'report',stamp(t_end)))
            assert report_body['endTime']==stamp(t_end)
            replay=api.action(worker,'submitReport',report_body);assert replay['id']==receipt['id'] and replay['replayed']
            d=api.detail(MANAGER,main)
            assert d['stageReported']==10 and d['finishedGoods']==0 and not d['paused']
            assert d['productiveSeconds']==2700 and d['stoppedSeconds']==900 and d['legacyReports']==0
            assert [r['productiveSeconds'] for r in d['reports']]==[1200,1500] and [r['quantity'] for r in d['reports']]==[3,7]
            assert [r['kind'] for r in d['history']]==['START','STOP','RESUME'] and d['history'][-1]['stopId']==stop['id']
            result.update(main=main,clock=dict(start=stamp(t0),stop=stamp(t20),resume=stamp(t35),end=stamp(t_end)),
                          reports=d['reports'],alarm=stop['alarm'],workSeconds=d['productiveSeconds'],stopSeconds=d['stoppedSeconds'])
            result['checks'].append('真实网页停工、复工及补报；安灯与设备双重校验；3+7、重复重放、重叠时段不重计；主管只读及跨账号隔离')
            for i,(actor,step) in enumerate(STAGES[1:],1):
                no=tasks[i];start(actor,no)
                q.execute("UPDATE mes_dispatch_work_event SET occurred_at=%s WHERE dispatch_no=%s AND kind='START'",(t0,no))
                if i==1:
                    version=api.detail(actor,no)['version']
                    trigger='tr_'+tag.lower()
                    q.execute("CREATE TRIGGER "+trigger+" BEFORE INSERT ON andon_alarm FOR EACH ROW BEGIN IF NEW.alarm_description='隔离回滚验证' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated rollback check'; END IF; END")
                    try:api.action(actor,'stopProduction',note(no,version,'rollback','隔离回滚验证','MATERIAL'),500)
                    finally:q.execute('DROP TRIGGER '+trigger)
                    assert api.detail(actor,no)['version']==version and not api.detail(actor,no)['paused']
                    gate=Barrier(2)
                    def compete(j):
                        gate.wait(timeout=8)
                        return api.action(actor,'stopProduction',note(no,version,'race'+str(j),'背光板缺料','MATERIAL'),None)
                    with ThreadPoolExecutor(max_workers=2) as pool: packets=list(pool.map(compete,range(2)))
                    codes=[p['code'] for p in packets];assert sorted(codes)==[200,409],codes
                    mat=api.detail(actor,no);assert mat['paused'] and not mat['blockedByEquipment'] and mat['openStop']['category']=='MATERIAL'
                    assert one('SELECT COUNT(*) FROM andon_alarm a JOIN dispatch_task d ON a.dispatch_id=d.dispatch_id WHERE d.dispatch_no=%s',no)==1
                    assert one('SELECT status FROM equipment WHERE equipment_code=%s',machines[i])=='IDLE'
                    api.action(actor,'resumeProduction',note(no,mat['version'],'restocked','物料已补齐'))
                    result['materialRace']=dict(dispatch=no,codes=codes,alarm=mat['openStop']['alarm'])
                if i==2:
                    api.action(actor,'stopProduction',note(no,api.detail(actor,no)['version'],'handoff','检测到接口线故障','EQUIPMENT'))
                    spare=insert('equipment',equipment_code=tag+'-SP',equipment_name='实训备用接口线',equipment_type='接口板线',status='IDLE')
                    path=BASE+'/api/mes/manager/dispatch-exceptions/'+no
                    supervisor=requests.post(path+'/detail',headers=api.headers[MANAGER],json={},timeout=20).json()['data']
                    cmd=dict(version=supervisor['row']['version'],targetOperatorId=uid[actor],targetEquipmentId=spare,reason='切换备用接口线')
                    receipt=requests.post(path+'/adjust',headers=api.headers[MANAGER],json=cmd,timeout=20).json()
                    assert receipt['code']==200,receipt.get('message')
                    api.action(actor,'startDispatch',{'dispatchId':no})
                    nd=api.detail(actor,no);assert nd['paused'] and not nd['blockedByEquipment']
                    api.action(actor,'submitReport',dict(dispatchId=no,reportQty=1,requestId=tag+'-no-restart'),409)
                    api.action(actor,'resumeProduction',note(no,nd['version'],'confirmed-spare','备用线试运转正常'))
                    time.sleep(1.1)
                    api.action(actor,'submitReport',dict(dispatchId=no,reportQty=10,requestId=tag+'-new-machine'))
                    history=api.detail(MANAGER,no)['history']
                    assert [e['equipment'] for e in history if e['kind'] in ('STOP','RESUME')]==[machines[i],tag+'-SP']
                    result['handoff']=dict(dispatch=no,oldEquipment=machines[i],newEquipment=tag+'-SP')
                elif i==3:
                    report=asyncio.run(with_browser(api,actor,no,'lost-receipt',station='display'))
                    after=api.detail(actor,no);assert len(after['reports'])==1 and after['stageReported']==3
                    time.sleep(1.1)
                    api.action(actor,'submitReport',dict(dispatchId=no,reportQty=7,requestId=tag+'-last-seven'))
                    result['reloadReplay']=dict(dispatch=no,report=report,afterReplayQuantity=3)
                else:
                    api.action(actor,'submitReport',dict(dispatchId=no,reportQty=10,requestId=tag+'-finish'+str(i),startTime=stamp(t0),endTime=stamp(t_end)))
                finished=one('SELECT completed_quantity FROM work_order WHERE work_order_id=%s',work)
                assert int(finished)==(10 if i==7 else 0),(step,finished)
            quantities=rows('SELECT d.dispatch_no,d.completed_quantity FROM dispatch_task d WHERE d.work_order_id=%s ORDER BY d.dispatch_id',work)
            assert [int(n) for _,n in quantities]==[10]*8
            assert int(one('SELECT sum(r.completed_quantity) FROM work_report r WHERE r.work_order_id=%s',work))==80
            assert api.detail(MANAGER,main)['finishedGoods']==10
            asyncio.run(with_browser(api,MANAGER,main,'manager'))
            result.update(stageTotals=[int(n) for _,n in quantities],allStageQuantity=80,finishedGoods=10)
            result['checks'].append('缺料并发两次只生成一条停工和报警，设备保持空闲；八工序逐道真实报工，各10台，前七道齐套0、八道齐套10；主管网页复核')
            result['checks'].append('报警写入失败时停工回滚；停工期间主管更换设备后仍须操作员确认复工；浏览器丢失成功响应且刷新后重试只保留原报工')
        finally:
            for no in tasks:
                q.execute("UPDATE dispatch_task SET status='CANCELLED' WHERE dispatch_no=%s AND status IN ('ACCEPTED','PRODUCING','RUNNING')",(no,))
            for ident,status,updated in original:
                q.execute("UPDATE dispatch_task SET status=%s,updated_at=%s WHERE dispatch_id=%s AND status='CANCELLED'",(status,updated,ident))
            for ident,status,updated in original:
                assert rows("SELECT status,updated_at FROM dispatch_task WHERE dispatch_id=%s",ident)==[(status,updated)]
            result['restoredBaseline']=len(original)


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config',type=Path,required=True); parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args();result={'passed':False,'checks':[]}
    try:
        verify(args,result);result['passed']=True
    finally:
        args.output.parent.mkdir(parents=True,exist_ok=True)
        args.output.write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf8')
