"""Real browser and MySQL acceptance, restricted to a disposable supervisor dispatch replica."""
import argparse
import asyncio
import json
import os
import re
import uuid
from concurrent.futures import ThreadPoolExecutor
from decimal import Decimal
from pathlib import Path
from threading import Barrier

import pymysql
import requests
from playwright.async_api import async_playwright

BASE = 'http://127.0.0.1:28290'
PREFIX = '/mes/manager/dispatch-exceptions'
MANAGERS = ('li_manager', 'operator02')
WORKERS = ('li_operator', 'wu_operator', 'bai_operator')


class Api:
    def __init__(self):
        self.tokens = {}
        self.profiles = {}
        for username in (*MANAGERS, *WORKERS, 'chen_qc'):
            login = requests.post(BASE+'/api/auth/login', json={'username':username,'password':os.environ['MES_DISPATCH_TEST_PASSWORD']},timeout=20).json()
            assert login['code']==200,username
            self.tokens[username]=login['data']['token']
            self.profiles[username]=self.call(username,'/auth/userInfo',get=True)
        assert all(self.profiles[m]['roleCode']=='MANAGER' for m in MANAGERS)

    def call(self,user,path,body=None,*,get=False,code=200):
        h={'Authorization':'Bearer '+self.tokens[user]} if user else {}
        pkt=requests.request('GET' if get else 'POST',BASE+'/api'+path,json=None if get else body or {},headers=h,timeout=35).json()
        if code is None:return pkt
        assert pkt['code']==code,(path,code,pkt.get('code'),pkt.get('message'))
        return pkt.get('data')

    def action(self,user,action,code=200,**fields):
        role='manager' if user in MANAGERS else 'operator'
        return self.call(user,'/mes/action',{'action':action,'operator':user,'roleKey':role,'payload':fields},code=code)

    def detail(self,no,user=MANAGERS[0]):
        return self.call(user,PREFIX+'/'+no+'/detail')

    def inbox(self,user):
        return self.call(user,'/mes/notifications/inbox',get=True)


async def open_dialog(browser,api,user,no):
    context=await browser.new_context(viewport={'width':1536,'height':960})
    # Use Windows fallback fonts during offline acceptance; all MES requests still reach the real server.
    await context.route(re.compile(r'^https://fonts\.(?:googleapis|gstatic)\.com/'),lambda route:route.abort())
    profile={**api.profiles[user],'roleKey':'manager'}
    await context.add_init_script('sessionStorage.setItem("token",'+json.dumps(api.tokens[user])+');sessionStorage.setItem("userInfo",'+json.dumps(json.dumps(profile))+');')
    page=await context.new_page()
    await page.goto(BASE+'/production/dispatch',wait_until='domcontentloaded')
    await page.get_by_role('button',name='异常联查',exact=True).click()
    dlg=page.get_by_role('dialog')
    await dlg.get_by_placeholder('派工单、工单、操作员或设备').fill(no)
    await dlg.locator('tbody tr').filter(has_text=no).first.get_by_role('button',name='联查',exact=True).click()
    await dlg.get_by_text('有效报工',exact=True).wait_for()
    return page,dlg


async def browser_ops(api,no,targets=None):
    async with async_playwright() as p:
        browser=await p.chromium.launch(executable_path=os.environ.get('MES_TEST_CHROMIUM'),headless=True)
        try:
            if targets is None:
                page,dlg=await open_dialog(browser,api,MANAGERS[0],no)
                await dlg.locator('textarea').fill('请核对积压任务并接单')
                async with page.expect_response(lambda r:r.url.endswith('/remind')) as receipt:
                    await dlg.get_by_role('button',name='确认催办').click()
                pkt=await (await receipt.value).json();assert pkt['code']==200,pkt.get('message')
                await dlg.locator('tbody tr').filter(has_text='请核对积压任务并接单').filter(has_text=MANAGERS[0]).first.wait_for()
                return pkt['data']
            pages=await asyncio.gather(*(open_dialog(browser,api,m,no) for m in MANAGERS))
            ready=0
            both=asyncio.Event()
            async def simultaneous(route):
                nonlocal ready
                ready+=1
                if ready==2: both.set()
                await asyncio.wait_for(both.wait(),20)
                await route.continue_()
            async def adjust(i):
                page,dlg=pages[i]; user,machine=targets[i]
                await dlg.get_by_text('调整安排',exact=True).click()
                await dlg.locator('.el-select__wrapper').nth(0).click()
                await page.get_by_role('option',name=re.compile(user)).click()
                await dlg.locator('.el-select__wrapper').nth(1).click()
                await page.get_by_role('option',name=re.compile(re.escape(machine))).click()
                await dlg.locator('textarea').fill('故障换线 '+MANAGERS[i])
                await page.route('**/dispatch-exceptions/*/adjust',simultaneous)
                async with page.expect_response(lambda r:r.url.endswith('/adjust'),timeout=40000) as receipt:
                    await dlg.get_by_role('button',name='确认调整').click()
                packet=await (await receipt.value).json()
                if packet['code']==409:
                    await dlg.locator('.el-alert').filter(has_text=packet['message']).wait_for()
                elif packet['code']==200:
                    await dlg.locator('tbody tr').filter(has_text='故障换线 '+MANAGERS[i]).wait_for()
                return packet
            results=await asyncio.gather(adjust(0),adjust(1),return_exceptions=True)
            for result in results:
                if isinstance(result,BaseException):raise result
            assert ready==2
            return results
        finally:
            await browser.close()


def verify(args,result):
    cfg=json.loads(args.config.read_text(encoding='utf-8-sig'))
    if not re.fullmatch(r'mes_demo_dispatch_[0-9]+',cfg['database']) or not cfg['username'].startswith('dx_'):
        raise ValueError('Only a disposable supervisor test database is accepted')
    tag='DX'+uuid.uuid4().hex[:7].upper();result.update(database=cfg['database'],fixture=tag)
    with pymysql.connect(host='127.0.0.1',port=23306,user=cfg['username'],password=cfg['password'],database=cfg['database'],autocommit=True) as db,db.cursor() as q:
        def rows(sql,*params):
            q.execute(sql,params);return list(q.fetchall())
        def insert(table,**values):
            assert all(re.fullmatch('[a-z_]+',n) for n in [table,*values])
            q.execute('INSERT INTO '+table+'('+','.join(values)+') VALUES ('+','.join(['%s']*len(values))+')',tuple(values.values()))
            return q.lastrowid
        assert rows('SELECT DATABASE(),@@port')[0]==(cfg['database'],23306)
        for grant, in rows('SHOW GRANTS'):
            if grant.startswith('GRANT USAGE ON *.* TO '):continue
            scope=re.search(r'\bON (\S+) TO ',grant)
            assert scope and scope[1].replace('`','').replace('\\_','_')==cfg['database']+'.*','Test user must be restricted to the replica'
        api=Api()
        # Check the HTTP instance is connected to this exact copy before changing any copied duty.
        probe=insert('equipment',equipment_code=tag+'-A',equipment_name=tag+' 原线',equipment_type='主板线',workshop='主板装配一车间',status='IDLE')
        eq={tag+'-A':probe}
        for suffix in ('B','C','D'):
            eq[tag+'-'+suffix]=insert('equipment',equipment_code=tag+'-'+suffix,equipment_name=tag+' 共享线 '+suffix,equipment_type='主板线',status='IDLE')
        wo_ids=[]
        plan=insert('production_plan',plan_no=tag+'-P',plan_name='主管派工独立验收',planned_start_date='2026-12-01',planned_end_date='2026-12-15',plan_status='EXECUTING')
        for suffix in ('1','2','3'):
            no=tag+'-W'+suffix
            wo_ids.append(insert('work_order',work_order_no=no,plan_id=plan,material_id=7,route_id=1,planned_quantity=10,status='RELEASED'))
        ids=dict(rows("SELECT username,user_id FROM `user` WHERE username IN ('li_operator','wu_operator','bai_operator')"))
        # The normal snapshot is cached. A unique read-only detail proves which live backend is being exercised.
        probe_no=tag+'-PROBE'
        insert('dispatch_task',dispatch_no=probe_no,work_order_id=wo_ids[-1],operator_id=ids['li_operator'],
               assigned_quantity=1,status='CANCELLED')
        assert api.detail(probe_no)['row']['task']['planNo']==tag+'-P'
        parked=rows("""SELECT d.dispatch_id,d.status,d.updated_at FROM dispatch_task d JOIN work_order w ON w.work_order_id=d.work_order_id
                       WHERE d.operator_id IN (%s,%s,%s) AND d.status IN ('ASSIGNED','ACCEPTED','PRODUCING','RUNNING')
                       AND w.status NOT IN ('COMPLETED','CANCELLED','CLOSED')""",*ids.values())
        made=[]
        try:
            for i,_,updated in parked:q.execute("UPDATE dispatch_task SET status='CANCELLED',updated_at=%s WHERE dispatch_id=%s",(updated,i))
            for i in range(3):
                rec=api.action(MANAGERS[0],'createDispatch',workOrderId=tag+'-W'+str(i+1),processStep='主板装配',
                               operator='li_operator',planQty=10,equipmentCode=tag+'-A',equipment=tag+' 原线')
                made.append(rec['id'])
            no,queued,third=made;result['dispatches']=made;result['workOrder']=tag+'-W1'
            q.execute("UPDATE dispatch_task SET assigned_at=DATE_SUB(NOW(),INTERVAL 45 MINUTE) WHERE dispatch_no=%s",(no,))
            board=api.call(MANAGERS[0],PREFIX+'/list')
            by_no={r['task']['dispatchNo']:r for r in board['rows']}
            codes=lambda row:{x['code'] for x in row['issues']}
            assert codes(by_no[no])=={'BACKLOG','OVERDUE'} and codes(by_no[queued])=={'BACKLOG'}
            assert by_no[no]['waitedMinutes']>=45
            v=api.detail(no)['row']['version']
            for user,code in ((None,401),('li_operator',403)):
                api.call(user,PREFIX+'/list',code=code)
                for op in ('detail','remind','adjust'):
                    api.call(user,PREFIX+'/'+no+'/'+op,{'version':v,'reason':'权限验证'},code=code)
            api.call('li_operator','/mes/notifications/inbox?username=bai_operator',get=True,code=403)
            api.call(MANAGERS[0],PREFIX+'/'+no+'/remind',{'version':v,'reason':' '},code=400)
            reminder=asyncio.run(browser_ops(api,no))
            assert reminder['recipient']=='li_operator' and reminder['confirmedBy']==MANAGERS[0]
            api.call(MANAGERS[0],PREFIX+'/'+no+'/remind',{'version':v,'reason':'重复'},code=409)
            assert any(n.get('dispatchNo')==no and '请核对积压任务并接单' in n.get('content','') for n in api.inbox('li_operator'))
            assert not any(n.get('dispatchNo')==no for n in api.inbox('wu_operator'))
            result['checks'].append('积压、超时、浏览器催办、接收人隔离、重复催办及角色权限')

            api.action('li_operator','acceptDispatch',dispatchId=no)
            assert api.action('li_operator','pickAllMaterials',dispatchId=no)['allDone']
            api.action('li_operator','startDispatch',dispatchId=no)
            first=api.action('li_operator','submitReport',dispatchId=no,reportQty=3,requestId=tag+'-first')
            d_id=rows('SELECT dispatch_id FROM dispatch_task WHERE dispatch_no=%s',no)[0][0]
            original=rows('SELECT report_no,operator_id,equipment_id,completed_quantity FROM work_report WHERE dispatch_id=%s',d_id)
            started=rows('SELECT actual_start_time FROM work_order WHERE work_order_id=%s',wo_ids[0])[0][0]
            assert original==[(first['id'],ids['li_operator'],probe,Decimal(3))]
            q.execute("UPDATE equipment SET status='FAULT' WHERE equipment_id=%s",(probe,))
            def alarm(suffix,equipment_id,status):
                return insert('andon_alarm',alarm_no=tag+suffix,dispatch_id=d_id,equipment_id=equipment_id,alarm_type='EQUIPMENT',
                              alarm_level='IMPORTANT',alarm_description='实训设备故障',alarm_status=status,reported_by=ids['li_operator'])
            active_alarm=alarm('-AL',probe,'OPEN')
            alarm('-CLOSED',probe,'CLOSED')
            unrelated=insert('equipment',equipment_code=tag+'-UN',equipment_name='旁线',equipment_type='贴附机',status='IDLE')
            alarm('-UNRELATED',unrelated,'OPEN')
            detail=api.detail(no); assert codes(detail['row'])=={'EQUIPMENT'}
            assert [a['no'] for a in detail['row']['alarms']]==[tag+'-AL']
            assert detail['row']['remaining']==7 and detail['row']['task']['reported']==3
            assert {c['worker']['username'] for c in detail['choices']}>=set(WORKERS[1:])
            result['checks'].append('准确关联设备、派工、工单及计划；排除已关闭和原设备不一致的报警')

            def adjust_payload(revision,recipient,machine,reason):
                return dict(version=revision,targetOperatorId=ids[recipient],targetEquipmentId=eq[machine],reason=reason,operator='forged')
            def submit(task,user,body,code=200):
                return api.call(user,PREFIX+'/'+task+'/adjust',body,code=code)
            audit_count=lambda:rows('SELECT COUNT(*) FROM mes_dispatch_supervisor_action WHERE dispatch_id=%s',d_id)[0][0]
            before=rows('SELECT operator_id,equipment_id,status,assigned_quantity,completed_quantity FROM dispatch_task WHERE dispatch_id=%s',d_id)
            q.execute("UPDATE equipment SET status='IDLE' WHERE equipment_id=%s",(probe,));q.execute("UPDATE andon_alarm SET alarm_status='CLOSED' WHERE alarm_id=%s",(active_alarm,))
            submit(no,MANAGERS[0],adjust_payload(detail['row']['version'],'wu_operator',tag+'-B','依据已过期'),409)
            q.execute("UPDATE equipment SET status='FAULT' WHERE equipment_id=%s",(probe,));q.execute("UPDATE andon_alarm SET alarm_status='OPEN' WHERE alarm_id=%s",(active_alarm,))
            old=api.detail(no)['row']['version']
            # Fail the audit write after the assignment update; both must roll back.
            trigger='tr_'+tag.lower()
            q.execute("CREATE TRIGGER "+trigger+" BEFORE INSERT ON mes_dispatch_supervisor_action FOR EACH ROW BEGIN IF NEW.reason='rollback-check' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated audit rollback'; END IF; END")
            try:
                submit(no,MANAGERS[0],adjust_payload(old,'wu_operator',tag+'-B','rollback-check'),500)
            finally:q.execute('DROP TRIGGER '+trigger)
            assert rows('SELECT operator_id,equipment_id,status,assigned_quantity,completed_quantity FROM dispatch_task WHERE dispatch_id=%s',d_id)==before and audit_count()==1
            targets=[('wu_operator',tag+'-B'),('bai_operator',tag+'-C')]
            outcomes=asyncio.run(browser_ops(api,no,targets))
            assert sorted(x['code'] for x in outcomes)==[200,409],[(x['code'],x.get('message')) for x in outcomes]
            wi=next(i for i,x in enumerate(outcomes) if x['code']==200)
            winner=MANAGERS[wi]; owner,machine=targets[wi]; other,m2=targets[1-wi]
            changed=api.detail(no)
            assert changed['row']['task']['status']=='ASSIGNED' and changed['row']['task']['username']==owner
            assert changed['row']['task']['assigned']==10 and changed['row']['task']['reported']==3 and changed['row']['remaining']==7
            fact=changed['history'][0]['facts'];assert fact['actor']==winner and fact['reason']=='故障换线 '+winner
            assert fact['fromOperator']=='li_operator' and fact['toOperator']==owner and fact['toEquipment']==machine and audit_count()==2
            assert rows('SELECT report_no,operator_id,equipment_id,completed_quantity FROM work_report WHERE dispatch_id=%s',d_id)==original
            assert rows('SELECT COUNT(*) FROM dispatch_task WHERE work_order_id=%s',wo_ids[0])[0][0]==1
            assert not any(n.get('dispatchNo')==no for n in api.inbox('li_operator'))
            assert any(n.get('dispatchNo')==no and fact['reason'] in n.get('content','') for n in api.inbox(owner))
            assert not any(n.get('dispatchNo')==no for n in api.inbox(other))
            entry=next(t for t in api.call(winner,'/mes/snapshot',get=True)['dispatches'] if t['id']==no)
            assert (entry['operator'],entry['equipmentId'],entry['completedQty'])==(owner,eq[machine],3)
            assert entry['equipment']!=tag+' 原线'
            result['race']={'codes':[x['code'] for x in outcomes],'accounts':list(MANAGERS),'winner':winner,'loser':MANAGERS[1-wi],
                            'oldOperator':'li_operator','newOperator':owner,'newEquipment':machine,'reason':fact['reason'],
                            'assigned':10,'reported':3,'remaining':7,'dispatchRows':1}
            result['checks'].append('两名主管在独立浏览器会话同时确认不同安排，仅一次成功；来源报工、唯一派工及通知归属正确')

            # A queued handoff also cannot be offered to a second supervisor as a free new target.
            v2=api.detail(queued)['row']['version']
            submit(queued,winner,adjust_payload(v2,owner,tag+'-D','人员已被占用'),409)
            submit(queued,winner,adjust_payload(v2,other,machine,'设备已被占用'),409)
            pending=[queued,third]; versions=[api.detail(x)['row']['version'] for x in pending]; gate=Barrier(2)
            def compete(i):
                gate.wait(timeout=8)
                return submit(pending[i],MANAGERS[i],adjust_payload(versions[i],other,m2,'并发调入空闲资源'),code=None)
            with ThreadPoolExecutor(max_workers=2) as pool: pair=list(pool.map(compete,range(2)))
            assert sorted(x['code'] for x in pair)==[200,409],[(x['code'],x.get('message')) for x in pair]
            assert rows("SELECT COUNT(*) FROM dispatch_task WHERE operator_id=%s AND equipment_id=%s AND status='ASSIGNED'",ids[other],eq[m2])[0][0]==1
            result['resourceChecks']={'personOnly':409,'machineOnly':409,'twoTasksSameTargets':[x['code'] for x in pair]}
            moved=pending[next(i for i,x in enumerate(pair) if x['code']==200)]
            assert api.detail(moved)['history'][0]['facts']['actor']==MANAGERS[pending.index(moved)]
            api.action('li_operator','submitReport',code=403,dispatchId=no,reportQty=1,requestId=tag+'-former')
            api.action(owner,'acceptDispatch',dispatchId=no)
            api.action(owner,'startDispatch',dispatchId=no)
            assert rows('SELECT actual_start_time FROM work_order WHERE work_order_id=%s',wo_ids[0])[0][0]==started
            api.action(owner,'submitReport',code=500,dispatchId=no,reportQty=8,requestId=tag+'-over')
            second=api.action(owner,'submitReport',dispatchId=no,reportQty=7,requestId=tag+'-finish')
            replay=api.action(owner,'submitReport',dispatchId=no,reportQty=7,requestId=tag+'-finish')
            assert second['id']==replay['id'] and replay.get('replayed')
            data=rows('SELECT operator_id,equipment_id,completed_quantity FROM work_report WHERE dispatch_id=%s ORDER BY report_id',d_id)
            assert data==[(ids['li_operator'],probe,Decimal(3)),(ids[owner],eq[machine],Decimal(7))]
            final=api.detail(no)
            assert (final['row']['task']['status'],final['row']['task']['reported'],final['row']['remaining'])==('COMPLETED',10,0)
            assert not final['canAdjust'] and not final['canRemind'] and len(final['history'])==2
            result['final']={'status':'COMPLETED','reports':[[first['id'],'li_operator',3],[second['id'],owner,7]],
                             'reported':10,'remaining':0,'retryCreatedExtraReport':False,'historyCount':2}
            result['checks'].append('独立抢占人员或设备被拒，跨任务竞争只成功一次；旧操作员被拒、新操作员接续报工、超量拦截、重试不重复')
            # A second task stays with its original operator across an equipment-only transfer.
            same=next(task for task in pending if task!=moved)
            assert api.detail(same)['canAdjust']
            q.execute('UPDATE dispatch_task SET completed_quantity=1 WHERE dispatch_no=%s',(same,))
            bad=api.detail(same);assert not bad['row']['quantitiesMatch'] and not bad['canAdjust']
            submit(same,winner,adjust_payload(bad['row']['version'],'li_operator',tag+'-D','数量待核对'),409)
            q.execute('UPDATE dispatch_task SET completed_quantity=0 WHERE dispatch_no=%s',(same,))
            result['checks'].append('派工累计与有效报工不一致时停止调整；关闭任务保留处置历史；回执写入失败整笔回滚')
            q.execute("UPDATE equipment SET status='IDLE' WHERE equipment_id=%s",(probe,))
            q.execute("UPDATE andon_alarm SET alarm_status='CLOSED' WHERE alarm_id=%s",(active_alarm,))
            api.action('li_operator','acceptDispatch',dispatchId=same)
            assert api.action('li_operator','pickAllMaterials',dispatchId=same)['allDone']
            api.action('li_operator','startDispatch',dispatchId=same)
            q.execute("UPDATE equipment SET status='FAULT' WHERE equipment_id=%s",(probe,))
            stale=api.detail(same)['row']['version']
            api.action('li_operator','submitReport',dispatchId=same,reportQty=2,requestId=tag+'-already-done')
            submit(same,winner,adjust_payload(stale,'li_operator',tag+'-D','报工已变化'),409)
            current=api.detail(same)['row']; accepted_at=current['task']['acceptedAt']
            assert current['task']['status']=='PRODUCING' and current['remaining']==8
            response=submit(same,winner,adjust_payload(current['version'],'li_operator',tag+'-D','保留操作员更换故障线'))
            assert (response['recipient'],response['status'],response['reported'],response['remaining'])==('li_operator','ACCEPTED',2,8)
            changed=api.detail(same)
            assert changed['row']['task']['acceptedAt']==accepted_at and changed['row']['task']['equipmentCode']==tag+'-D'
            assert changed['history'][0]['facts']['actor']==winner and changed['reports'][0]['equipment']==tag+'-A'
            api.action('li_operator','submitReport',code=409,dispatchId=same,reportQty=8,requestId=tag+'-before-restart')
            api.action('li_operator','startDispatch',dispatchId=same)
            api.action('li_operator','submitReport',dispatchId=same,reportQty=8,requestId=tag+'-same-finish')
            closed=api.detail(same)
            assert closed['row']['remaining']==0 and closed['row']['task']['reported']==10
            assert [(r['operator'],r['equipment'],r['quantity']) for r in closed['reports']]==[
                ('li_operator',tag+'-D',8),('li_operator',tag+'-A',2)]
            result['equipmentOnly']={'dispatch':same,'operator':'li_operator','reportedAtAdjustment':2,'remainingAtAdjustment':8,
                                     'stateAfterAdjustment':'ACCEPTED','staleAfterReport':409,'reportsByEquipment':[[tag+'-A',2],[tag+'-D',8]],'finalRemaining':0}
            result['checks'].append('报工使旧版调整失效；仅换设备保留原接单人和接单时间，复工前后分别计入原设备与新设备')

            # The two source duties now share neither an operator, a machine, nor a work order.
            # A single free target pair is the only reason their concurrent transfers must conflict.
            insert('work_order',work_order_no=tag+'-W4',plan_id=plan,material_id=7,route_id=1,planned_quantity=10,status='RELEASED')
            separate=api.action(winner,'createDispatch',workOrderId=tag+'-W4',processStep='主板装配',operator=owner,
                                equipmentCode=machine,planQty=10)['id']
            made.append(separate)
            sources=[moved,separate]
            q.execute('UPDATE dispatch_task SET assigned_at=DATE_SUB(NOW(),INTERVAL 45 MINUTE) WHERE dispatch_no IN (%s,%s)',sources)
            review=[api.detail(x)['row'] for x in sources]
            assert all(len({r['task'][field] for r in review})==2 for field in ('operatorId','equipmentId','workOrderId'))
            gate=Barrier(2)
            def from_separate_sources(i):
                gate.wait(timeout=8)
                return submit(sources[i],MANAGERS[i],adjust_payload(review[i]['version'],'li_operator',tag+'-D','不同工单同时申请同一资源'),code=None)
            with ThreadPoolExecutor(max_workers=2) as pool: competing=list(pool.map(from_separate_sources,range(2)))
            assert sorted(x['code'] for x in competing)==[200,409]
            loser_index=next(i for i,r in enumerate(competing) if r['code']==409)
            assert '占用' in competing[loser_index]['message'] and 'OVERDUE' in codes(api.detail(sources[loser_index])['row'])
            assert rows("SELECT COUNT(*) FROM dispatch_task WHERE (operator_id=%s OR equipment_id=%s) AND status IN ('ASSIGNED','ACCEPTED','PRODUCING','RUNNING') AND work_order_id IN (SELECT work_order_id FROM work_order WHERE status NOT IN ('COMPLETED','CANCELLED','CLOSED'))",ids['li_operator'],eq[tag+'-D'])[0][0]==1
            result['independentRace']={'dispatches':sources,'sourceWorkers':[r['task']['username'] for r in review],
                                       'sourceEquipment':[r['task']['equipmentCode'] for r in review],
                                       'codes':[r['code'] for r in competing],'targetWorker':'li_operator','targetEquipment':tag+'-D',
                                       'remainingException':sources[loser_index],'reason':competing[loser_index]['message']}
            result['checks'].append('不同人员、设备及工单同时调入同一套空闲资源，只允许一笔落库，另一张仍留在超时异常列表')
        finally:
            # Release only test-created active claims before restoring the copied accounts' original duties.
            for no in made:
                q.execute("UPDATE dispatch_task SET status='CANCELLED' WHERE dispatch_no=%s AND status IN ('ACCEPTED','PRODUCING','RUNNING')",(no,))
            for i,status,updated in parked:
                q.execute("UPDATE dispatch_task SET status=%s,updated_at=%s WHERE dispatch_id=%s AND status='CANCELLED'",(status,updated,i))


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config',type=Path,required=True);parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args();result={'passed':False,'checks':[]}
    try:
        verify(args,result);result['passed']=True
    finally:
        args.output.parent.mkdir(parents=True,exist_ok=True)
        args.output.write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf8')
