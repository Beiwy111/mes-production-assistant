"""Run both P1 business paths in one isolated Windows MES and observe its actual dashboard."""
import argparse
import json
import os
import re
import time
import uuid
from datetime import datetime, timedelta, timezone
from decimal import Decimal
from pathlib import Path

import pymysql
import requests
from playwright.sync_api import sync_playwright, TimeoutError as BrowserTimeout

TRAINING_PORTS = {(23606,26680,26672,28688,28690), (23706,26780,26772,28788,28790)}
CN = timezone(timedelta(hours=8))
ORDER, PLANNER, MANAGER = 'zhang_order', 'li_planner', 'li_manager'
QC, WH, REPAIRER = 'chen_qc', 'zhou_warehouse', 'tang_operator'
STATIONS = [
    ('主板装配', 'li_operator', 'EQ-MB-01'),
    ('电源板装配', 'huang_operator', 'EQ-PB-01'),
    ('接口板装配', 'yang_operator', 'EQ-IF-01'),
    ('显示屏加工', 'zhao_operator', 'EQ-DISP-01'),
    ('面板贴附', 'wang_operator', 'EQ-001'),
    ('外壳装配', 'gu_operator', 'EQ-SH-01'),
    ('整机组装', 'sun_operator', 'EQ-003'),
    ('支架底座装配', 'han_operator', 'EQ-BR-01'),
]
KEYS = ('dispatched', 'reported', 'qualified', 'received')


def timestamp():
    return datetime.now(CN).isoformat(timespec='milliseconds')


def check(condition, label, actual=None):
    if not condition:
        raise AssertionError(f'{label}，实测 {actual}')


class Database:
    def __init__(self, connection):
        self.connection = connection

    def rows(self, sql, *values):
        with self.connection.cursor() as cur:
            cur.execute(sql, values)
            return list(cur.fetchall())

    def one(self, sql, *values):
        rows = self.rows(sql, *values)
        check(len(rows) == 1, '预期恰好一条记录', rows)
        return rows[0]

    def execute(self, sql, *values):
        with self.connection.cursor() as cur:
            cur.execute(sql, values)
            return cur.rowcount

    def counters(self):
        # Independent business tables, compared to both dashboard HTTP and its rendered DOM.
        queries = (
            "dispatch_task WHERE DATE(assigned_at)=CURRENT_DATE",
            "work_report WHERE DATE(created_at)=CURRENT_DATE",
            "quality_inspection WHERE DATE(inspected_at)=CURRENT_DATE AND inspection_result='QUALIFIED'",
            "inventory_transaction WHERE DATE(handled_at)=CURRENT_DATE AND transaction_type='PRODUCT_IN'",
        )
        return {k:self.one('SELECT COUNT(*) n FROM '+q)['n'] for k,q in zip(KEYS,queries)}

    def tasks(self, inspection):
        state = json.loads(self.one("SELECT state_json FROM mes_core_runtime_state WHERE state_key='core'")['state_json'])
        return [t for t in state['inboundTasks'] if t.get('refNo') == inspection]

    def inspection(self, number):
        return self.one("""SELECT q.inspection_id id,q.inspection_no no,q.work_order_id workOrderId,
            q.work_report_id reportId,q.material_id materialId,q.batch_no batch,q.inspection_category category,
            q.inspection_status status,q.inspection_result result,l.lot_quantity lot,l.source_type lotSource,
            q.sample_quantity sample,q.qualified_quantity good,q.unqualified_quantity bad
            FROM quality_inspection q JOIN quality_inspection_lot l ON l.inspection_id=q.inspection_id
            AND l.inspection_no=q.inspection_no WHERE q.inspection_no=%s""", number)

    def rounds(self, number):
        return self.rows("""SELECT round_id id,event_type event,inspection_status status,inspection_result result,
            sample_quantity sample,qualified_quantity good,unqualified_quantity bad,operator_name actor
            FROM quality_inspection_round WHERE inspection_no=%s ORDER BY round_id""", number)

    def progress(self, order):
        return self.one("""SELECT p.plan_no plan,p.plan_status planStatus,l.item_status lineStatus,
            l.planned_quantity planQty,l.completed_quantity planDone,w.work_order_no workOrder,w.status workStatus,
            w.planned_quantity workQty,w.completed_quantity finished,w.qualified_quantity released
            FROM work_order w JOIN production_plan_item l ON l.plan_item_id=w.plan_item_id
            JOIN production_plan p ON p.plan_id=w.plan_id AND p.plan_id=l.plan_id WHERE w.work_order_no=%s""",order)


class Api:
    def __init__(self, log, ui_port=28690):
        self.log = log
        self.base = f'http://127.0.0.1:{ui_port}'
        self.client = requests.Session()
        self.client.trust_env = False
        self.tokens, self.profiles = {}, {}

    def login(self, user):
        response = self.client.post(self.base+'/api/auth/login',json={
            'username':user,'password':os.environ['MES_E2E_TEST_PASSWORD']},timeout=15).json()
        check(response['code']==200, '演示账号登录 '+user, response.get('code'))
        self.tokens[user] = response['data']['token']
        self.profiles[user] = self.call(user,'/auth/userInfo')

    def call(self, user, path, body=None, expected=200):
        if user not in self.tokens:
            self.login(user)
        response = self.client.request('GET' if body is None else 'POST',self.base+'/api'+path,
            json=body,headers={'Authorization':'Bearer '+self.tokens[user]},timeout=35)
        packet = response.json()
        action = (body or {}).get('action')
        self.log.append(dict(at=timestamp(),user=user,path=path,action=action,code=packet.get('code')))
        check(packet.get('code')==expected, f'{user} {action or path}', str(packet.get('message'))[:280])
        return packet.get('data')

    def action(self,user,name,**fields):
        return self.call(user,'/mes/action',{'action':name,'payload':fields})

    def context(self,browser,username,role):
        if username not in self.tokens:
            self.login(username)
        ctx = browser.new_context(viewport={'width':1536,'height':960})
        ctx.route(re.compile(r'^https://fonts\.(googleapis|gstatic)\.com/'), lambda route:route.abort())
        profile = dict(self.profiles[username],roleKey=role)
        ctx.add_init_script('sessionStorage.setItem("token",'+json.dumps(self.tokens[username])+');'
                            +'sessionStorage.setItem("userInfo",'+json.dumps(json.dumps(profile))+');')
        return ctx


# Only this observation tab suppresses the 30 s polling callback. The application,
# WebSocket delivery, axios requests, browser visibility and real MES data stay live.
BOARD_PROBE = """
const audit = window.p1Audit = {events:[],reads:[],pollTicks:0,ready:0};
const interval = window.setInterval.bind(window);
window.setInterval = (fn,ms,...args) => ms === 30000
    ? interval(()=>{audit.pollTicks++},ms) : interval(fn,ms,...args);
const Socket = window.WebSocket;
window.WebSocket = class extends Socket {
    constructor(url,...args) {
        super(url,...args);
        if (new URL(url,location.href).pathname !== '/api/training/events') return;
        this.addEventListener('message',({data})=>{
            const v=JSON.parse(data);
            if(v.type==='ready') audit.ready++;
            if(v.type==='business.changed') audit.events.push({type:v.eventType,doc:v.aggregateId,id:v.eventId,t:performance.now()});
        });
    }
};
const open=XMLHttpRequest.prototype.open;
XMLHttpRequest.prototype.open=function(method,url,...rest){
    if(method.toUpperCase()==='GET' && new URL(url,location.href).pathname==='/api/mes/dashboard/command-center'){
        const start=performance.now();
        this.addEventListener('load',()=>{
            const obj=JSON.parse(this.responseText);
            if(obj.code===200) audit.reads.push({start,end:performance.now(),counts:obj.data.todayHandoffs});
        });
    }
    return open.call(this,method,url,...rest);
};
"""


class Board:
    def __init__(self, browser, api, db, record):
        self.db, self.record = db,record
        self.ctx = api.context(browser, MANAGER,'manager')
        self.ctx.add_init_script(BOARD_PROBE)
        self.page = self.ctx.new_page()
        self.page.goto(api.base+'/production/command-center',wait_until='domcontentloaded')
        self.page.wait_for_function("p1Audit.ready===1 && p1Audit.reads.length && document.querySelector('[data-handoff]') && !document.hidden",timeout=25000)
        self.record['baseline'] = self.db.counters()
        self.wait_dom(self.record['baseline'])
        self.record['events'] = []
        self.record['gaps'] = []

    def fence(self):
        return self.page.evaluate('performance.now()')

    def wait_dom(self, counts):
        self.page.wait_for_function("""c=>Object.entries(c).every(([k,n])=>
            parseInt(document.querySelector('[data-handoff="'+k+'"]')?.textContent,10)===n)""",
            arg=counts,timeout=6500)

    def observe(self,label,fence,kind,docs,expected):
        sql = self.db.counters()
        check(sql==expected,label+' 独立数据库交接计数',dict(expected=expected,actual=sql))
        try:
            self.page.wait_for_function("""([since,typ,docs])=>docs.every(doc=>p1Audit.events.some(
                e=>e.t>=since && e.type===typ && e.doc===doc))""",arg=[fence,kind,docs],timeout=4800)
            matching = self.page.evaluate("""([since,typ,docs])=>p1Audit.events.filter(
                e=>e.t>=since && e.type===typ && docs.includes(e.doc))""",[fence,kind,docs])
            last=max(e['t'] for e in matching)
            self.page.wait_for_function("""([last,c])=>p1Audit.reads.some(r=>r.start>=last &&
                Object.entries(c).every(([k,n])=>r.counts[k]===n))""",arg=[last,expected],timeout=6500)
            self.wait_dom(expected)
            receipt=self.page.evaluate("""([last,c])=>p1Audit.reads.find(r=>r.start>=last &&
                Object.entries(c).every(([k,n])=>r.counts[k]===n))""",[last,expected])
            self.record['events'].append(dict(at=timestamp(),stage=label,eventType=kind,documents=docs,
                eventIds=[e['id'] for e in matching],dbAndDom=sql,readAfterEventMs=round(receipt['end']-last)))
        except BrowserTimeout:
            detail=self.page.evaluate("""([since,docs])=>({events:p1Audit.events.filter(e=>e.t>=since && docs.includes(e.doc)),
                rendered:Object.fromEntries([...document.querySelectorAll('[data-handoff]')].map(e=>[e.dataset.handoff,parseInt(e.textContent)]))})""",[fence,docs])
            self.record['gaps'].append(dict(at=timestamp(),stage=label,expectedEvent=kind,documents=docs,expectedCounts=expected,observed=detail))

    def finish(self):
        self.record['observer'] = self.page.evaluate("""()=>({socketReady:p1Audit.ready,skippedPollingTicks:p1Audit.pollTicks,
            dashboardResponses:p1Audit.reads.length,businessEvents:p1Audit.events.length,visible:!document.hidden})""")


def verify_outbox(db, dashboard):
    """Correlate socket receipts with durable writes even when the DOM counter stayed constant."""
    matched = set()
    for stage in dashboard['events']:
        for event_id in stage['eventIds']:
            event = db.one("SELECT event_type type,aggregate_id doc,status FROM mes_event_outbox WHERE event_id=%s",event_id)
            check(event['type']==stage['eventType'] and event['doc'] in stage['documents'] and event['status']=='PUBLISHED',
                  'WebSocket 消息对应已发布的业务事件',event)
            matched.add(event_id)
    missing = []
    for gap in dashboard['gaps']:
        for number in gap['documents']:
            events = db.rows("SELECT event_id id,status FROM mes_event_outbox WHERE event_type=%s AND aggregate_id=%s",
                             gap['expectedEvent'],number)
            missing.append(dict(stage=gap['stage'],document=number,expectedEvent=gap['expectedEvent'],persisted=events))
    return dict(distinctPublishedEvents=len(matched),gaps=missing)


def prepare_copy(db,api,tag):
    # All footprint below is confined to the new server and its schema; do not seed workflow outcomes.
    marker = tag+'-CHECK'
    db.execute("INSERT INTO material(material_code,material_name,material_type,unit) VALUES(%s,'联调连接标记','RAW','件')",marker)
    check(any(m['code']==marker for m in api.call(WH,'/warehouse/reconciliation/options',{})['materials']),'MES 与数据库指向同一副本')
    staff=[s[1] for s in STATIONS]+[REPAIRER]
    markers=','.join(['%s']*len(staff))
    old=db.rows(f"""SELECT d.dispatch_id id,d.dispatch_no no,u.username,d.status FROM dispatch_task d
        JOIN user u ON u.user_id=d.operator_id WHERE u.username IN ({markers}) AND d.assigned_at<CURRENT_DATE
        AND d.status IN ('ASSIGNED','ACCEPTED','PRODUCING','RUNNING') ORDER BY d.dispatch_id""",*staff)
    for row in old:
        db.execute("UPDATE dispatch_task SET status='CANCELLED' WHERE dispatch_id=%s AND dispatch_no=%s AND status=%s", row['id'], row['no'], row['status'])
    machines=[]
    for i,(step,_,source) in enumerate(STATIONS,1):
        code=tag+'-E'+str(i)
        count=db.execute("""INSERT INTO equipment(equipment_code,equipment_name,equipment_type,workshop,workstation,status)
            SELECT %s,%s,equipment_type,workshop,workstation,'IDLE' FROM equipment WHERE equipment_code=%s""",code,'联调'+step,source)
        check(count==1,'专用工位 '+step)
        machines.append(code)
    return dict(releasedHistoricalAssignments=old,testEquipment=machines)


def advances(base, **delta):
    return {key:value+delta.get(key,0) for key,value in base.items()}


def plan_and_dispatch(api,db,board,case,machines,tag):
    qty=case['quantity']
    today=db.one('SELECT CURRENT_DATE d')['d']
    material=db.one("SELECT material_id id FROM material WHERE material_code='PRD-001' AND material_type='FINISHED'")
    customer='实训整链'+tag+case['label']
    number=api.action(ORDER,'createOrder',customerName=customer,materialId=material['id'],productModel='DM-27-LCD-FHD',
                      quantity=qty,deliveryDate=str(today+timedelta(days=7)),remark='仅用于独立副本联调')['id']
    api.action(ORDER,'auditOrder',orderId=number,action='pass',reason='实训订单审核通过')
    order=db.one("""SELECT o.order_id id,o.order_no no,o.audit_status status,i.order_item_id line,i.quantity qty,i.material_id material
        FROM customer_order o JOIN customer_order_item i ON i.order_id=o.order_id WHERE o.order_no=%s""",number)
    check((order['qty'],order['status'],order['material'])==(qty,'PLAN_PENDING',material['id']),'订单审批、产品和需求数量',order)
    case['order']=order
    preview=api.action(PLANNER,'loadManualPlanWizard',orderId=number,plannedQty=qty)
    plan=api.action(PLANNER,'createPlan',orderId=number,planStart=str(today),planEnd=str(today+timedelta(days=3)),
                    plannedQty=qty,reviewVersion=preview['reviewVersion'])['id']
    def plan_record():
        return db.one("""SELECT p.plan_id id,p.plan_no no,p.source_order_id source,p.plan_status status,p.version_no version,
            l.plan_item_id line,l.order_item_id orderLine,l.material_id material,l.planned_quantity qty,u.username planner
            FROM production_plan p JOIN production_plan_item l ON l.plan_id=p.plan_id JOIN user u ON u.user_id=p.planner_id
            WHERE p.plan_no=%s""",plan)
    first=plan_record()
    check((first['source'],first['orderLine'],first['material'],first['qty'],first['planner'],first['status'])==
          (order['id'],order['line'],order['material'],qty,PLANNER,'DRAFT'),'生产计划的订单行、数量、责任人和初态',first)
    api.action(PLANNER,'publishPlan',planId=plan)
    check(plan_record()['status']=='PUBLISHED','计划发布')
    fence=board.fence()
    api.action(PLANNER,'submitPlanToManager',planId=plan)
    check(plan_record()['status']=='SUBMITTED','计划交主管')
    case['plan']=dict(first,states=['DRAFT','PUBLISHED','SUBMITTED'])
    board.observe(case['label']+'·计划交主管',fence,'production.plan.submitted',[plan],case['startCounters'])
    work=api.action(MANAGER,'createWorkOrder',planId=plan)['id']
    wo=db.one("""SELECT w.work_order_id id,w.work_order_no no,w.plan_id plan,w.plan_item_id line,w.material_id material,
            w.planned_quantity qty,w.status,u.username manager FROM work_order w JOIN user u ON u.user_id=w.created_by
            WHERE w.work_order_no=%s""",work)
    check((wo['plan'],wo['line'],wo['qty'],wo['material'],wo['manager'],wo['status'])==
          (first['id'],first['line'],qty,order['material'],MANAGER,'RELEASED'),'工单所属计划行及下达数量',wo)
    check(plan_record()['status']=='EXECUTING','计划进入执行')
    case.update(work=wo,operations=[])
    fence=board.fence()
    for (step,actor,_),equipment in zip(STATIONS,machines):
        out=api.action(MANAGER,'createDispatch',workOrderId=work,processStep=step,operator=actor,
                       planQty=qty,equipmentCode=equipment)
        row=db.one("""SELECT d.dispatch_id id,d.dispatch_no no,d.work_order_id work,s.step_name step,u.username operator,
            m.username manager,e.equipment_code machine,d.assigned_quantity qty,d.status FROM dispatch_task d
            JOIN process_step s ON s.step_id=d.step_id JOIN user u ON u.user_id=d.operator_id JOIN user m ON m.user_id=d.assigned_by
            JOIN equipment e ON e.equipment_id=d.equipment_id WHERE d.dispatch_no=%s""",out['id'])
        check((row['work'],row['step'],row['operator'],row['manager'],row['machine'],row['qty'],row['status'])==
              (wo['id'],step,actor,MANAGER,equipment,qty,'ASSIGNED'),'派工来源与实分数量',row)
        case['operations'].append(row)
    board.observe(case['label']+'·八道派工',fence,'production.dispatch.created',
                  [d['no'] for d in case['operations']],advances(case['startCounters'],dispatched=8))


def perform_task(api,db,dispatch,qty,actor,key):
    def state():
        return db.one('SELECT status,assigned_quantity assigned,accepted_quantity accepted,completed_quantity done FROM dispatch_task WHERE dispatch_no=%s',dispatch)
    api.action(actor,'acceptDispatch',dispatchId=dispatch)
    accepted=state()
    check((accepted['status'],accepted['assigned'])==('ACCEPTED',qty),'操作员接单状态及分配量',accepted)
    picked=api.action(actor,'pickAllMaterials',dispatchId=dispatch)
    check(picked['allDone'],'本派工领料确认',picked.get('allDone'))
    api.action(actor,'startDispatch',dispatchId=dispatch)
    check(state()['status']=='PRODUCING','开工状态')
    # The P1 time ledger uses whole seconds; exercise a real positive interval.
    time.sleep(1.05)
    resp=api.action(actor,'submitReport',dispatchId=dispatch,reportQty=qty,requestId=key)
    report=db.one("""SELECT r.report_id id,r.report_no no,r.work_order_id work,r.dispatch_id dispatch,
        u.username actor,r.completed_quantity qty,r.report_status status,d.status dispatchStatus,
        d.assigned_quantity assigned,d.completed_quantity done,r.equipment_id equipment,d.equipment_id dispatchEquipment,
        r.step_id step,d.step_id dispatchStep,t.productive_seconds seconds
        FROM work_report r JOIN dispatch_task d ON d.dispatch_id=r.dispatch_id JOIN user u ON u.user_id=r.operator_id
        JOIN mes_dispatch_work_event t ON t.dispatch_id=d.dispatch_id AND t.report_no=r.report_no AND t.kind='REPORT'
        WHERE r.report_no=%s AND d.dispatch_no=%s""",resp['id'],dispatch)
    check((report['actor'],report['qty'],report['status'],report['assigned'],report['done'])==
          (actor,qty,'SUBMITTED',qty,qty) and report['equipment']==report['dispatchEquipment']
          and report['step']==report['dispatchStep'] and report['seconds']>0,'报工人、设备、数量和实计工时',report)
    report['acceptedAtReceipt']=accepted['accepted']
    return resp,report


def produce(api,db,board,case):
    fence=board.fence()
    qty=case['quantity']
    for i,op in enumerate(case['operations']):
        resp,report=perform_task(api,db,op['no'],qty,op['operator'],case['order']['no']+'-'+str(i))
        progress=db.progress(case['work']['no'])
        check(report['dispatch']==op['id'] and report['work']==case['work']['id'],'报工回溯派工和工单',report)
        check(progress['finished']==(qty if i==7 else 0),'八道工序的成品齐套口径',progress)
        check(report['dispatchStatus']==('QC_PENDING' if i==7 else 'COMPLETED'),'报工后的派工状态',report)
        op.update(report=report,finishedAfter=progress['finished'])
        if i==7:
            check(resp.get('autoSubmittedQc') is True,'末道报工自动送检',resp.get('qcHint'))
            case['initial']=db.inspection(resp['inspectionNo'])
    ids=[op['report']['no'] for op in case['operations']]
    stage=advances(case['startCounters'],dispatched=8,reported=8)
    board.observe(case['label']+'·八道报工',fence,'production.reported',ids,stage)
    board.observe(case['label']+'·末道自动送检',fence,'quality.inspection.submitted',[case['initial']['no']],stage)
    h=case['initial'];final=case['operations'][-1]['report']
    check((h['workOrderId'],h['reportId'],h['materialId'],h['lot'],h['lotSource'],h['status'],h['sample'])==
          (case['work']['id'],final['id'],case['order']['material'],qty,'PRODUCTION','PENDING',0),'源报工、批量与未抽检状态',h)
    check(db.one('SELECT SUM(completed_quantity) n FROM work_report WHERE work_order_id=%s',case['work']['id'])['n']==qty*8,'工序报工量')
    check(db.progress(case['work']['no'])['released']==0,'终检前可放行量为零')
    check_unstocked(db,case,h['no'])
    return stage


def check_unstocked(db,case,inspection):
    check(not any(t['status']=='待入库' for t in db.tasks(inspection)),'未放行检验单不产生入库待办',inspection)
    check(db.one("SELECT COUNT(*) n FROM inventory_transaction WHERE related_work_order_id=%s AND transaction_type='PRODUCT_IN'",case['work']['id'])['n']==0,'未放行工单无入库流水')
    check(db.one('SELECT COUNT(*) n FROM inventory WHERE material_id=%s AND batch_no=%s',case['initial']['materialId'],case['initial']['batch'])['n']==0,'未放行批次无库存')


def measure(api,id,value,passed):
    api.call(QC,'/quality/inspection/items/save',dict(inspectionId=id,items=[
        dict(itemCode='E2E-HDMI',itemName='HDMI 输出',standardValue='稳定输出',measuredValue=value,result='PASSED' if passed else 'FAILED')]))


def pass_first(api,db,board,case,stage):
    h=case['initial']
    measure(api,h['id'],'稳定输出',True)
    fence=board.fence()
    api.call(QC,'/quality/inspection/pass',dict(inspectionId=h['id'],sampleQuantity=4,qualifiedQuantity=4,unqualifiedQuantity=0,remark='四台样本均通过'))
    board.observe('正常·终检放行',fence,'quality.inspection.changed',[h['no']],advances(stage,qualified=1))
    case['finalInspection']=db.inspection(h['no'])
    check((case['finalInspection']['sample'],case['finalInspection']['good'],case['finalInspection']['bad'])==(4,4,0),'正常批抽检结论')
    return advances(stage,qualified=1)


def rework(api,db,board,case,stage):
    h=case['initial'];number=h['no'];qid=h['id']
    measure(api,qid,'无信号',False)
    fence=board.fence()
    api.call(QC,'/quality/inspection/fail',dict(inspectionId=qid,sampleQuantity=4,qualifiedQuantity=3,
        unqualifiedQuantity=1,defectQuantity=1,defectType='接口无信号',defectReason='验收样本 HDMI 无输出',severity='GENERAL'))
    board.observe('返修·初检失败',fence,'quality.inspection.changed',[number],stage)
    failed=db.inspection(number)
    check((failed['status'],failed['sample'],failed['good'],failed['bad'])==('FAILED',4,3,1),'失败判定',failed)
    initial_rounds=db.rounds(number)
    decision=next(x for x in initial_rounds if x['status']=='FAILED')
    check_unstocked(db,case,number)
    nc=db.one("""SELECT nonconforming_id id,nonconforming_no no,inspection_id source,work_order_id work,
        quantity qty,handle_status status FROM nonconforming_product WHERE inspection_id=%s""",qid)
    check((nc['source'],nc['work'],nc['qty'],nc['status'])==(qid,case['work']['id'],1,'PENDING'),'不良品关联数量',nc)
    fence=board.fence()
    dn=api.action(QC,'reworkDefect',defectId=nc['no'],operatorUsername=REPAIRER,remark='更换接口排线后复测 HDMI')
    repair=db.one("""SELECT d.dispatch_id id,d.dispatch_no no,d.assigned_quantity qty,d.status,l.source_no source,l.defect_no defect,
        l.before_round_id beforeId,u.username operator,l.operator_name signed FROM quality_repair_link l
        JOIN dispatch_task d ON d.dispatch_id=l.dispatch_id AND d.dispatch_no=l.dispatch_no JOIN user u ON u.user_id=d.operator_id
        WHERE d.dispatch_no=%s""",dn)
    check((repair['qty'],repair['source'],repair['defect'],repair['beforeId'],repair['operator'],repair['signed'])==
          (1,number,nc['no'],decision['id'],REPAIRER,QC),'返修派工必须关联真实不良数量及原判定',repair)
    stage=advances(stage,dispatched=1)
    board.observe('返修·派给返修工位',fence,'production.dispatch.created',[dn],stage)
    created=db.rows("""SELECT event_id id,status FROM mes_event_outbox
        WHERE event_type='production.dispatch.created' AND aggregate_id=%s""",dn)
    if len(created)!=1:
        case['findings'].append('返修派工的创建事件笔数为 '+str(len(created)))
    fence=board.fence()
    _,wr=perform_task(api,db,dn,1,REPAIRER,case['order']['no']+'-repair')
    check(wr['dispatch']==repair['id'] and wr['work']==case['work']['id'],'返修报工来源',wr)
    check(db.progress(case['work']['no'])['finished']==case['quantity'],'返修报工不可重复增加成品')
    stage=advances(stage,reported=1)
    board.observe('返修·操作员返修报工',fence,'production.reported',[wr['no']],stage)
    fence=board.fence()
    child=api.action(REPAIRER,'submitToInspection',dispatchId=dn)
    secondary=db.inspection(child)
    check((secondary['lotSource'],secondary['lot'],secondary['reportId'],secondary['workOrderId'],secondary['category'])==
          ('REWORK',1,wr['id'],case['work']['id'],'SEMI_FINISHED'),'返修件的独立送检回执',secondary)
    board.observe('返修·返修件送检',fence,'quality.inspection.submitted',[child],stage)
    measure(api,secondary['id'],'更换排线后稳定输出',True)
    fence=board.fence()
    api.call(QC,'/quality/inspection/pass',dict(inspectionId=secondary['id'],sampleQuantity=1,qualifiedQuantity=1,unqualifiedQuantity=0,remark='返修件复测通过'))
    stage=advances(stage,qualified=1)
    board.observe('返修·单件复测通过',fence,'quality.inspection.changed',[child],stage)
    link=db.one("""SELECT l.source_no source,l.target_no target,l.defect_no defect,l.dispatch_no dispatch,
        r.round_id afterId,r.inspection_result result,r.sample_quantity sample,r.qualified_quantity good,n.handle_status status
        FROM quality_repair_link l JOIN quality_inspection_round r ON r.round_id=l.after_round_id AND r.inspection_id=l.target_id
        JOIN nonconforming_product n ON n.nonconforming_id=l.defect_id WHERE l.dispatch_no=%s""",dn)
    check((link['source'],link['target'],link['result'],link['status'],link['sample'],link['good'])==
          (number,child,'QUALIFIED','COMPLETED',1,1),'返修与复测闭环',link)
    check_unstocked(db,case,child)
    check_unstocked(db,case,number)
    check(db.progress(case['work']['no'])['released']==0,'单件复测后原整批仍隔离')
    repair_status=db.one('SELECT status FROM dispatch_task WHERE dispatch_no=%s',dn)['status']
    case['repair']=dict(initial=failed,initialRound=decision,defect=nc,dispatch=repair,report=wr,
                        child=db.inspection(child),link=link,dispatchAfterChild=repair_status,dispatchCreatedEvents=created,
                        beforeLotRelease={'pendingWarehouseTasks':0,'postedReceipts':0,'releasedUnits':0,
                                          'workStatus':db.progress(case['work']['no'])['workStatus']})
    check(case['repair']['beforeLotRelease']['workStatus']!='COMPLETED','单件返修完成前后均须等待原批放行')
    fence=board.fence()
    api.call(QC,'/quality/inspection/recheck',dict(inspectionId=qid,reason='返修单件已复测，复核原批次全部成品'))
    board.observe('返修·原批申请复检',fence,'quality.inspection.changed',[number],stage)
    measure(api,qid,'原批全部复测稳定',True)
    fence=board.fence()
    api.call(QC,'/quality/inspection/recheckPass',dict(inspectionId=qid,sampleQuantity=case['quantity'],remark='原批全检通过，申请成品入库'))
    stage=advances(stage,qualified=1)
    board.observe('返修·原批复检放行',fence,'quality.inspection.changed',[number],stage)
    rounds=db.rounds(number)
    check(rounds[:len(initial_rounds)]==initial_rounds and rounds[-1]['event']=='RECHECK_PASSED','保留初检原判定及复检记录',rounds)
    items=db.rows("""SELECT r.round_id id,i.measured_value measured,i.result FROM quality_inspection_round r
        JOIN quality_inspection_round_item i ON i.round_id=r.round_id WHERE r.round_id IN (%s,%s) ORDER BY r.round_id""",decision['id'],rounds[-1]['id'])
    check([(i['measured'],i['result']) for i in items]==[('无信号','FAILED'),('原批全部复测稳定','PASSED')],'失败和复检项目原值',items)
    case['repair'].update(originalRounds=rounds,retainedMeasurements=items)
    case['finalInspection']=db.inspection(number)
    return stage


def receive(browser,api,db,board,case,stage):
    h=case['finalInspection'];qty=case['quantity']
    released=db.progress(case['work']['no'])
    case['afterLotReleaseBeforeInbound']=released
    if (released['workStatus'],released['planStatus'],released['lineStatus'])!=('COMPLETED',)*3:
        case['findings'].append('已放行、仓库尚未入库时，计划或工单仍未完结')
    check((h['status'],h['result'],h['lot'],h['good'],h['bad'])==('PASSED','QUALIFIED',qty,h['sample'],0),'成品源检验允许放行',h)
    pending=[t for t in db.tasks(h['no']) if t['status']=='待入库']
    check(len(pending)==1,'成品待入库任务唯一',len(pending))
    task=pending[0]
    check((task['refNo'],int(task['inspectionId']),task['orderId'],task['workOrderId'],task['batchNo'],int(task['quantity']))==
          (h['no'],h['id'],case['order']['no'],case['work']['no'],h['batch'],qty),'待办、工单、订单、批次与放行数量一致',task['id'])
    start=db.one('SELECT COALESCE(SUM(quantity_on_hand),0) qty FROM inventory WHERE material_id=%s AND batch_no=%s',h['materialId'],h['batch'])['qty']
    check(start==0,'验收批入库前余额',start)
    slot=api.call(WH,'/warehouse/slots/available?category=FINISHED')[0]['slotCode']
    ctx=api.context(browser,WH,'warehouse')
    try:
        pg=ctx.new_page();pg.set_default_timeout(12000)
        pg.goto(api.base+'/warehouse/inbound-hub?tab=finished',wait_until='domcontentloaded')
        with pg.expect_response(lambda r:r.url.endswith('/warehouse/reconciliation/inbound-review')) as view:
            pg.locator('tbody tr').filter(has_text=h['batch']).first.click()
        review=view.value.json()['data']
        check(review['allowed'] and (review['inspectionNo'],review['lot'],review['released'],review['sample'])==
              (h['no'],qty,qty,h['sample']),'仓管页面放行复核',review)
        pg.locator('.inbound-slot .el-select__wrapper').click()
        pg.get_by_role('option').filter(has_text=slot).first.click()
        fence=board.fence()
        with pg.expect_response(lambda r:r.url.endswith('/mes/action') and r.request.post_data_json.get('action')=='confirmInbound') as posted:
            pg.get_by_role('button',name='确认入库',exact=True).click()
        response=posted.value;packet=response.json()
        check(packet['code']==200 and response.request.post_data_json['payload']['reviewVersion']==review['version'],'仓管页面按本次放行版本确认',packet.get('message'))
    finally:
        ctx.close()
    board.observe(case['label']+'·仓管网页入库',fence,'warehouse.inbound.confirmed',[h['no']],advances(stage,received=1))
    flow=db.one("""SELECT t.transaction_no receipt,t.quantity qty,t.inventory_id inventory,t.location_code slot,
        t.warehouse_code warehouse,t.batch_no batch,t.material_id material,u.username actor,
        i.quantity_on_hand book,i.quantity_available available,s.inventory_id slotStock,b.barcode_no barcode,
        b.quantity barcodeQty,b.source_no barcodeSource,b.related_work_order_id barcodeWork
        FROM inventory_transaction t JOIN inventory i ON i.inventory_id=t.inventory_id
        JOIN warehouse_location_slot s ON s.slot_code=t.location_code JOIN inventory_barcode b ON b.inventory_id=i.inventory_id
        JOIN user u ON u.user_id=t.handled_by WHERE t.related_work_order_id=%s AND t.transaction_type='PRODUCT_IN'""",case['work']['id'])
    check((flow['receipt'],flow['qty'],flow['slot'],flow['batch'],flow['material'],flow['actor'],flow['book']-start,flow['available'],flow['barcodeQty'],flow['barcodeSource'],flow['barcodeWork'])==
          ('ITQI'+str(h['id']),qty,slot,h['batch'],h['materialId'],WH,qty,qty,qty,task['id'],case['work']['id'])
          and flow['inventory']==flow['slotStock'],'入库流水、条码、存放库位与来源',flow)
    scope=dict(materialId=h['materialId'],warehouseCode=flow['warehouse'],locationCode=slot,batchNo=h['batch'])
    details=api.call(WH,'/warehouse/reconciliation/detail',dict(scope=scope))
    check(details['total']==1 and details['row']['bookQuantity']==details['row']['expected']==qty
          and (details['flows'][0]['inspectionNo'],details['flows'][0]['workOrderNo'])==(h['no'],case['work']['no']),'仓储联查复核')
    retry=api.call(WH,'/mes/action',dict(action='confirmInbound',payload=dict(taskId=task['id'],slotCode=slot,reviewVersion=review['version'])),expected=409)
    check(db.one("SELECT COUNT(*) n FROM inventory_transaction WHERE related_work_order_id=%s AND transaction_type='PRODUCT_IN'",case['work']['id'])['n']==1,'重复确认后唯一流水')
    check(any(t['id']==task['id'] and t['status']=='已入库' for t in db.tasks(h['no'])),'待办已入库')
    case['receipt']=dict(flow,task=task['id'],repeatCode=409,expectedBook=details['row']['expected'])
    case['end']=db.progress(case['work']['no'])
    case['endCounters']=db.counters()
    end=case['end']
    check((end['planQty'],end['planDone'],end['workQty'],end['finished'],end['released'])==(qty,)*5,'计划、工单、合格数量一致',end)
    problems=case['findings']
    if (end['planStatus'],end['lineStatus'],end['workStatus'])!=('COMPLETED',)*3:
        problems.append('入库后计划、计划行、工单未全部完结：'+str((end['planStatus'],end['lineStatus'],end['workStatus'])))
    reports=[op['report'] for op in case['operations']]
    if 'repair' in case:
        reports.append(case['repair']['report'])
        if case['repair']['dispatchAfterChild']!='COMPLETED':
            problems.append('返修件复测已通过，返修派工仍为 '+case['repair']['dispatchAfterChild'])
    bad=[r['no'] for r in reports if r['acceptedAtReceipt']!=r['assigned']]
    if bad:problems.append('已接单的接收数量与整单分配量不符，涉及 '+str(len(bad))+' 张派工')


def run(args,out):
    cfg=json.loads(args.config.read_text(encoding='utf-8-sig'))
    check(re.fullmatch(r'mes_demo_fivestage_\d+',cfg['database']) and re.fullmatch(r'p1e_\d+',cfg['username'])
        and (cfg['mysqlPort'],cfg['redisPort'],cfg['rabbitPort'],cfg['httpPort'],cfg['uiPort']) in TRAINING_PORTS,'独立副本配置')
    tag='F5'+uuid.uuid4().hex[:7].upper();out.update(fixture=tag,database=cfg['database'])
    with pymysql.connect(host='127.0.0.1',port=cfg['mysqlPort'],user=cfg['username'],password=cfg['password'],database=cfg['database'],
                         autocommit=True,cursorclass=pymysql.cursors.DictCursor) as conn:
        db=Database(conn)
        guard=db.one('SELECT DATABASE() db,@@port port,@@datadir path')
        check(guard['db']==cfg['database'] and guard['port']==cfg['mysqlPort'] and Path(guard['path']).resolve()==(args.config.parent/'mysql').resolve(),'MySQL 实例及副本身份')
        for row in db.rows('SHOW GRANTS'):
            grant=next(iter(row.values()))
            if grant.startswith('GRANT USAGE ON *.* TO '):continue
            group=re.search(r'\bON (\S+) TO ',grant)
            check(group and group[1].replace(chr(96),'').replace('\\_','_')==cfg['database']+'.*','仅允许当前副本权限')
        api=Api(out['requests'],cfg['uiPort'])
        out['ports']={k:cfg[k] for k in ('mysqlPort','redisPort','rabbitPort','httpPort','uiPort')}
        out['preparation']=prepare_copy(db,api,tag)
        with sync_playwright() as pw:
            browser=pw.chromium.launch(executable_path=os.environ['MES_TEST_CHROMIUM'],headless=True,args=['--enable-unsafe-swiftshader'])
            board=Board(browser,api,db,out['dashboard'])
            try:
                for label,quantity in [('正常',12),('返修',10)]:
                    case=dict(label=label,quantity=quantity,startCounters=db.counters(),findings=[],started=timestamp())
                    out['cases'].append(case)
                    plan_and_dispatch(api,db,board,case,out['preparation']['testEquipment'],tag)
                    print(label,'计划派工',case['work']['no'],flush=True)
                    stage=produce(api,db,board,case)
                    print(label,'八道报工及送检',case['initial']['no'],flush=True)
                    stage=(pass_first if label=='正常' else rework)(api,db,board,case,stage)
                    receive(browser,api,db,board,case,stage)
                    case['finishedAt']=timestamp()
                    print(label,'已核对库存',case['receipt']['receipt'],flush=True)
                out['endCounters']=db.counters()
                check(out['endCounters']==advances(out['dashboard']['baseline'],dispatched=17,reported=17,qualified=3,received=2),'两条链合计',out['endCounters'])
                check(len({c['receipt']['receipt'] for c in out['cases']})==2,'两批独立流水')
                out['dashboard']['outboxEvidence']=verify_outbox(db,board.record)
                out['passed']=not board.record['gaps'] and not any(c['findings'] for c in out['cases'])
            finally:
                board.finish()
                browser.close()


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args()
    record={'started':timestamp(),'passed':False,'requests':[],'dashboard':{},'cases':[]}
    try:
        run(args,record)
    except Exception as err:
        record['error']=str(err)[:1500]
        raise
    finally:
        record['finished']=timestamp()
        args.output.parent.mkdir(parents=True,exist_ok=True)
        args.output.write_text(json.dumps(record,ensure_ascii=False,indent=2,
            default=lambda v:int(v) if isinstance(v,Decimal) and v==int(v) else str(v)),encoding='utf8')
    raise SystemExit(0 if record['passed'] else 1)
