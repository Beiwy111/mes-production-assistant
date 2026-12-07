"""Windows P2 acceptance. Only the dedicated 23806/23807 pair inside the supplied stage may be controlled."""
import argparse
import hashlib
import json
import os
import re
import shutil
import socket
import subprocess
import time
import uuid
from datetime import datetime, timezone, timedelta
from pathlib import Path

import pymysql
import requests
from playwright.sync_api import sync_playwright

BASE = 'http://127.0.0.1:28890'
HISTORY = '/quality/reports/history'
FP, SEMI, RAW = 'FINISHED_PRODUCT', 'SEMI_FINISHED', 'RAW_MATERIAL'
QC, WH, OP = 'chen_qc', 'zhou_warehouse', 'han_operator'
DECIDED = {'PASSED', 'FAILED', 'CLOSED'}


def now():
    return datetime.now(timezone(timedelta(hours=8))).isoformat(timespec='milliseconds')


def check(test, label, actual=None):
    if not test:
        raise AssertionError(f'{label}: {actual}')


def digest(value):
    data = json.dumps(value, sort_keys=True, ensure_ascii=False, separators=(',', ':'), default=str)
    return hashlib.sha256(data.encode()).hexdigest()


class Node:
    def __init__(self, stage, cfg, replica):
        self.id = 102 if replica else 101
        self.dir = stage / ('replica' if replica else 'primary')
        self.port = cfg['replicaPort' if replica else 'primaryPort']
        self.password = cfg['replicaRoot' if replica else 'primaryRoot']
        self.account = cfg['reader' if replica else 'app']

    def connection(self):
        return pymysql.connect(host='127.0.0.1',port=self.port, user='root',password=self.password,
                               database='mes_training', autocommit=True,charset='utf8mb4',
                               connect_timeout=3,read_timeout=35,cursorclass=pymysql.cursors.DictCursor)

    def rows(self, sql, *args):
        with self.connection() as db, db.cursor() as cur:
            cur.execute(sql, args or None)
            return list(cur.fetchall())

    def one(self, sql, *args):
        result = self.rows(sql, *args)
        check(len(result)==1, 'expected one database row', len(result))
        return result[0]

    def value(self, sql, *args):
        return next(iter(self.one(sql,*args).values()))

    def execute(self, sql, *args):
        with self.connection() as db, db.cursor() as cur:
            cur.execute(sql,args or None)
            return cur.lastrowid

    def guard(self):
        r=self.one('SELECT @@server_id id,@@datadir folder,@@port port,@@gtid_mode gtid,@@server_uuid uuid')
        check((r['id'],r['port'],r['gtid'])==(self.id,self.port,'ON') and
              Path(r['folder']).resolve()==self.dir.resolve(),'isolated server identity')
        return r['uuid']

    def trace(self, since, until):
        return self.rows("""SELECT server_id sid,thread_id tid,CONVERT(argument USING utf8mb4) argument FROM mysql.general_log
            WHERE event_time BETWEEN %s AND %s AND user_host LIKE %s
              AND command_type IN ('Query','Execute') ORDER BY event_time""",since,until,self.account+'[%')


class Api:
    def __init__(self):
        self.client=requests.Session()
        self.client.trust_env=False
        self.tokens={}

    def login(self,user):
        data=self.client.post(BASE+'/api/auth/login',json={'username':user,'password':os.environ['MES_REPORT_TEST_PASSWORD']},timeout=12).json()
        check(data.get('code')==200,'login '+user,data.get('code'))
        self.tokens[user]=data['data']['token']

    def request(self,path,body=None,user=QC,primary=False,params=None,expected=200):
        headers={}
        if user:
            if user not in self.tokens:self.login(user)
            headers['Authorization']='Bearer '+self.tokens[user]
        if primary:headers['X-MES-Primary']='true'
        resp=self.client.request('GET' if body is None else 'POST',BASE+'/api'+path,params=params,
                                 json=body,headers=headers,timeout=25)
        packet=resp.json()
        check(packet.get('code')==expected,path,(packet.get('code'),str(packet.get('message'))[:240]))
        measured=resp.headers.get('X-MES-DB-Server-Id')
        return packet.get('data'),int(measured) if measured else None

    def data(self,*args,**kwargs):
        return self.request(*args,**kwargs)[0]

    def action(self,user,command,**payload):
        return self.data('/mes/action',{'action':command,'payload':payload},user)


def caught_up(primary,replica):
    target=primary.value('SELECT @@GLOBAL.gtid_executed')
    check(bool(target),'source GTID')
    check(replica.value('SELECT WAIT_FOR_EXECUTED_GTID_SET(%s,25)',target)==0,'real GTID catch-up')
    state=replica.one('SHOW REPLICA STATUS')
    check(state['Replica_IO_Running']=='Yes' and state['Replica_SQL_Running']=='Yes','replication threads')
    return target


def has_listener(port):
    try:
        with socket.create_connection(('127.0.0.1',port),timeout=.4):return True
    except OSError:return False


def wait_for(fn,seconds,label):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        try:
            if fn():return
        except (pymysql.MySQLError,OSError):pass
        time.sleep(.25)
    raise RuntimeError(label)


def restart_replica(stage,db):
    check(db.id==102 and db.port==23807 and db.dir.resolve()==(stage/'replica').resolve(),'replica restart guard')
    if not has_listener(db.port):
        binary=shutil.which('mysqld.exe')
        check(binary and (db.dir/'auto.cnf').is_file(),'existing training data directory')
        args=[binary,'--no-defaults','--datadir='+str(db.dir),'--bind-address=127.0.0.1','--port=23807',
              '--mysqlx=OFF','--server-id=102','--gtid-mode=ON','--enforce-gtid-consistency=ON','--log-bin=mes-bin',
              '--relay-log=mes-relay','--binlog-format=ROW','--read-only=ON','--super-read-only=ON',
              '--default-time-zone=+08:00','--innodb-buffer-pool-size=128M','--max-connections=60',
              '--log-error='+str(stage/'logs'/'replica.log')]
        subprocess.Popen(args,cwd=db.dir,stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,
                         creationflags=subprocess.CREATE_NO_WINDOW)
    wait_for(db.guard,25,'replica did not return')
    state=db.one('SHOW REPLICA STATUS')
    if state['Replica_IO_Running']!='Yes' or state['Replica_SQL_Running']!='Yes':
        db.execute('START REPLICA')
    wait_for(lambda: db.one('SHOW REPLICA STATUS')['Replica_IO_Running']=='Yes',12,'replica I/O restart')


def log_on(node):
    node.execute("SET GLOBAL log_output='TABLE'")
    node.execute('SET GLOBAL general_log=ON')


def readonly_proof(db):
    return db.one("""SELECT state_version version,SHA2(CAST(state_json AS CHAR),256) runtimeHash,
        (SELECT COUNT(*) FROM quality_inspection_round) rounds,(SELECT COUNT(*) FROM inventory_transaction) postings
        FROM mes_core_runtime_state WHERE state_key='core'""")


def read_report(api,primary,target,method,params,force=False):
    start=primary.value('SELECT NOW(6)')
    t=time.monotonic()
    data,sid=api.request(HISTORY+'/'+method,params=params,primary=force)
    ms=round(1000*(time.monotonic()-t),1)
    stop=primary.value('SELECT NOW(6)')
    check(sid==target.id,'@@server_id on report connection',(sid,target.id))
    trace=target.trace(start,stop)
    probes={r['tid'] for r in trace if r['argument'].strip().lower()=='select @@server_id' and r['sid']==sid}
    check(len(probes)==1,'report diagnostic appears in MySQL query log',len(probes))
    tid=next(iter(probes))
    sql=[' '.join(r['argument'].lower().split()) for r in trace if r['tid']==tid]
    check(any('from quality_inspection ' in s for s in sql),'business data on same connection',tid)
    if method=='catalog':check(any('from nonconforming_product np' in s for s in sql),'nonconformities on same connection')
    elif data:check(any('from quality_inspection_item ' in s for s in sql),'inspection items on same connection')
    check(not any(re.match(r'^(update|insert|delete|replace|create|alter|drop)\b',s) for s in sql),'report query wrote data',tid)
    return data,dict(query=method,params=params,forcedPrimary=force,serverId=sid,threadId=tid,
                     sha256=digest(data),elapsedMs=ms)


def catalog_oracle(api,category):
    inspections=api.data('/quality/inspection/views')
    nonconformities=api.data('/quality/nonconforming/views')
    return {'inspections':[r for r in inspections if r['inspectionCategory']==category and r['inspectionStatus'] in DECIDED],
            'nonconformities':[r for r in nonconformities if r.get('inspectionCategory')==category and r.get('handleStatus') in ('COMPLETED','DONE')]}


def ordered(catalog):
    return {key:sorted(catalog[key],key=lambda r:r[id_field])
            for key,id_field in [('inspections','inspectionId'),('nonconformities','nonconformingId')]}


def phase(api,primary,target,name,baseline,control,control_is_historical,out):
    summary=dict(stage=name,at=now(),reads=[])
    state=readonly_proof(primary)
    for cat in (FP,SEMI,RAW):
        params={'category':cat}
        catalog,read=read_report(api,primary,target,'catalog',params)
        reference,forced=read_report(api,primary,primary,'catalog',params,True)
        check(reference==catalog and ordered(catalog)==ordered(catalog_oracle(api,cat)),name+' historical catalog',cat)
        listed=[r['inspectionNo'] for r in catalog['inspections']]
        if cat==FP:
            check(all(n in listed for n in ('QI202612001','QI202612002')) and 'QI202612003' not in listed,'finished-product scope')
            check((control['no'] in listed)==control_is_historical,'control visible at correct committed state',name)
        if cat==SEMI:check('QI202612003' in listed,'repair child visible only in its category')
        read.update(inspections=len(listed),nonconformities=len(catalog['nonconformities']),primarySha256=forced['sha256'])
        summary['reads'].append(read)
    for number,expected in baseline['returned'].items():
        params={'category':expected['inspectionCategory'],'inspectionId':expected['inspectionId']}
        actual,read=read_report(api,primary,target,'inspection',params)
        reference,forced=read_report(api,primary,primary,'inspection',params,True)
        check(actual==expected==reference,name+' full P1 report comparison',number)
        read.update(inspection=number,lot=actual['lotQuantity'],sample=actual['sampleQuantity'],
                    good=actual['qualifiedQuantity'],bad=actual['unqualifiedQuantity'],items=len(actual['items']),
                    defects=len(actual['nonconformingList']),primarySha256=forced['sha256'])
        summary['reads'].append(read)
    header,receipt=read_report(api,primary,target,'inspection',dict(category=FP,inspectionId=control['id']))
    check(bool(header)==control_is_historical,name+' saved control detail',bool(header))
    if header:check((header['lotQuantity'],header['sampleQuantity'],header['qualifiedQuantity'])==(6,2,2),'control released quantity')
    summary['reads'].append(receipt)
    check(state==readonly_proof(primary),'reads must not rewrite runtime reports, inspection history or stock',name)
    summary.update(primaryBusinessFingerprint=state,controlHistorical=control_is_historical)
    out['phases'].append(summary)
    print(name,'@@server_id',target.id,'P1 三张已保存检验单与主库逐字段一致',flush=True)


def prepare_control(api,db,tag):
    owner=api.data('/auth/userInfo',user=OP)['userId']
    step=db.value("SELECT step_id FROM process_step WHERE step_name='支架底座装配' ORDER BY step_id LIMIT 1")
    mat=db.value("SELECT material_id FROM material WHERE material_code='PRD-001'")
    wo=db.execute("INSERT INTO work_order(work_order_no,material_id,planned_quantity,completed_quantity,status) VALUES(%s,%s,6,6,'PRODUCING')",tag+'-WO',mat)
    eq=db.execute("INSERT INTO equipment(equipment_code,equipment_name,equipment_type,status) VALUES(%s,'历史报表验收','支架线','IDLE')",tag+'-EQ')
    dn=tag+'-DT'
    di=db.execute("""INSERT INTO dispatch_task(dispatch_no,work_order_id,step_id,operator_id,equipment_id,assigned_quantity,
        accepted_quantity,completed_quantity,status) VALUES(%s,%s,%s,%s,%s,6,6,6,'PRODUCING')""",dn,wo,step,owner,eq)
    db.execute("""INSERT INTO work_report(report_no,work_order_id,dispatch_id,step_id,operator_id,equipment_id,report_date,
      completed_quantity,qualified_quantity,report_status) VALUES(%s,%s,%s,%s,%s,%s,CURRENT_DATE,6,6,'SUBMITTED')""",tag+'-WR',wo,di,step,owner,eq)
    no=api.action(OP,'submitToInspection',dispatchId=dn)
    header=db.one("SELECT inspection_id id,inspection_no no,batch_no batch,inspection_status status FROM quality_inspection WHERE inspection_no=%s",no)
    check(header['status']=='PENDING','new pending control',header)
    return dict(header,workId=wo,workNo=tag+'-WO')


def browser_reports(api,baseline,control,expected,check_pending=False):
    """Use the actual all-records view, history catalog, summary and detail selector."""
    profile=api.data('/auth/userInfo',user=QC)
    with sync_playwright() as p:
        browser=p.chromium.launch(executable_path=os.environ['MES_TEST_CHROMIUM'],headless=True)
        try:
            ctx=browser.new_context(viewport={'width':1440,'height':950})
            ctx.route(re.compile(r'^https://fonts\.(?:googleapis|gstatic)\.com/'),lambda route:route.abort())
            ctx.add_init_script('sessionStorage.setItem("token",'+json.dumps(api.tokens[QC])+');'
                                +'sessionStorage.setItem("userInfo",'+json.dumps(json.dumps(dict(profile,roleKey='quality')))+');')
            pg=ctx.new_page();pg.set_default_timeout(15000)
            network=[]
            def track(response):
                path=response.url.split('/api/',1)
                if len(path)==2 and (path[1].startswith('quality/') or path[1].startswith('mes/quality/reports/')):
                    network.append(dict(path='/'+path[1],method=response.request.method,
                                        serverId=response.headers.get('x-mes-db-server-id')))
            pg.on('response',track)
            pg.goto(BASE+'/quality/fp/print',wait_until='domcontentloaded')
            grid=pg.locator('.card-grid')
            pg.wait_for_function("performance.getEntriesByType('resource').some(x=>x.name.includes('/quality/inspection/views'))")
            maincard=grid.locator('.print-card').filter(has_text='包含检测项明细')
            dlg=pg.get_by_role('dialog')
            def select(no):
                dlg.locator('.info-table').wait_for()
                title=dlg.locator('.report-no')
                if no not in title.inner_text():
                    dlg.locator('.el-select__wrapper').click()
                    pg.get_by_role('option',name=re.compile(re.escape(no))).click()
                title.filter(has_text=no).wait_for()
            maincard.click()
            if check_pending:
                select(control['no'])
                check(any(r['path'].startswith('/quality/inspection/detail?') and str(control['id']) in r['path'] for r in network),
                      'pending report uses existing primary interface')
            select('QI202612001')
            check(any(r['path'].startswith(HISTORY+'/inspection?') and r['serverId']==str(expected) for r in network),'automatic historical detail in all-records mode')
            dlg.locator('.el-dialog__headerbtn').click()
            dlg.wait_for(state='hidden')
            with pg.expect_response(lambda r:'/api'+HISTORY+'/catalog?' in r.url) as req:
                pg.get_by_text('仅看历史记录',exact=True).click()
            check(req.value.headers.get('x-mes-db-server-id')==str(expected),'browser historical catalog route')
            grid.locator('.print-card').filter(has_text='质检记录汇总').click()
            rows={}
            for no in ('QI202612001','QI202612002'):
                line=dlg.locator('tbody tr').filter(has_text=no)
                cells=line.locator('td').all_text_contents();ref=baseline['returned'][no]
                check([int(cells[i]) for i in (4,5,6)]==[ref['sampleQuantity'],ref['qualifiedQuantity'],ref['unqualifiedQuantity']],'browser summary counts',cells)
                rows[no]=cells
            check(dlg.locator('tbody tr').filter(has_text='QI202612003').count()==0,'repair-piece sheet excluded from finished-product summary')
            dlg.locator('.el-dialog__headerbtn').click()
            dlg.wait_for(state='hidden')
            maincard.click()
            rendered=[]
            for no in ('QI202612001','QI202612002'):
                select(no)
                body=dlg.locator('#print-area').inner_text()
                reference=next(r['text'] for r in baseline['rendered'] if r['inspection']==no)
                check(body.split()==reference.split(),'before/after actual rendered report',no)
                rendered.append(dict(inspection=no,sha256=digest(body.split())))
            check(not any(r['method']!='GET' for r in network),'browser generated a report while browsing',network)
            return dict(serverId=expected,summary=rows,rendered=rendered,requests=network)
        finally:browser.close()


def prove_primary_write(api,primary,name,call,patterns):
    start=primary.value('SELECT NOW(6)')
    result=call()
    end=primary.value('SELECT NOW(6)')
    actual=primary.trace(start,end)
    groups={}
    for table,pattern in patterns.items():
        groups[table]=sorted({r['tid'] for r in actual if r['sid']==101 and re.search(pattern,r['argument'],re.I)})
        check(groups[table],name+' actual application SQL on primary '+table)
    return result,dict(name=name,at=now(),serverId=primary.value('SELECT @@server_id'),writeConnectionIds=groups)


def acceptance(config,out,resume=None):
    stage=config.parent.resolve()
    cfg=json.loads(config.read_text(encoding='utf-8-sig'))
    check(stage.parent==Path(r'D:\mes-training-p1') and re.fullmatch(r'quality-history-\d+-\d+',stage.name)
          and cfg['database']=='mes_training' and
          [cfg[k] for k in ('primaryPort','replicaPort','redisPort','httpPort','uiPort')]==[23806,23807,26880,28888,28890],
          'training control guard')
    primary=Node(stage,cfg,False);replica=Node(stage,cfg,True)
    original_uuid=replica.guard()
    check(primary.guard()!=original_uuid and replica.value('SELECT @@super_read_only')==1,'separate read-only replica')
    state=replica.one('SHOW REPLICA STATUS')
    check(state['Source_Host']=='127.0.0.1' and state['Source_Port']==23806 and state['Source_Server_Id']==101 and state['Auto_Position']==1,'replica channel identity')
    out['setup']=json.loads((stage/'checks'/'replication-start.json').read_text(encoding='utf8'))
    baseline=json.loads((stage/'checks'/'before-page.json').read_text(encoding='utf8'))
    check(baseline['database']==out['setup']['sourceDb'],'P1 database provenance')
    out['originalPage']=dict(source=baseline['database'],requests=baseline['network'])
    api=Api()
    for u in (QC,WH,OP,'li_manager','li_planner'):api.login(u)
    # Join a server-only fixture marker to its unique live option before using write-capable business endpoints.
    if resume:
        check(resume.resolve().parent==stage/'checks','pending fixture must belong to this stage')
        previous=json.loads(resume.read_text(encoding='utf8'))
        tag=previous['fixture']
        check(re.fullmatch(r'P2Q[A-F0-9]{7}',tag) and not previous['passed'],'only an unfinished local trial may resume')
        marker=primary.value('SELECT material_id FROM material WHERE material_code=%s',tag)
    else:
        tag='P2Q'+uuid.uuid4().hex[:7].upper()
        marker=primary.execute("INSERT INTO material(material_code,material_name,material_type,unit) VALUES(%s,'报表副本连接标记','RAW','件')",tag)
    check(any(m['id']==marker and m['code']==tag for m in api.data('/warehouse/reconciliation/options',{},WH)['materials']),'HTTP app points to guarded primary')
    if resume:
        control=previous['control']
        row=primary.one("""SELECT w.work_order_no work,q.inspection_status status FROM quality_inspection q
              JOIN work_order w ON w.work_order_id=q.work_order_id WHERE q.inspection_id=%s AND q.inspection_no=%s
              AND w.work_order_id=%s""", control['id'],control['no'],control['workId'])
        check(row==dict(work=tag+'-WO',status='PENDING'),'control already acted upon or does not belong to this trial',row)
    else:control=prepare_control(api,primary,tag)
    out.update(fixture=tag,control=control)
    caught_up(primary,replica)
    log_config=[node.one('SELECT @@global.general_log enabled,@@global.log_output destination') for node in (primary,replica)]
    down_or_paused=False
    try:
        for node in (primary,replica):log_on(node)
        for user,code in ((None,401),(OP,403),(WH,403),('li_manager',200),('li_planner',200)):
            api.request(HISTORY+'/catalog',params={'category':FP},user=user,expected=code)
            api.request(HISTORY+'/inspection',params={'category':FP,'inspectionId':control['id']},user=user,expected=code)
        api.request(HISTORY+'/catalog',params={'category':'OTHER'},expected=400)
        wrong=api.data(HISTORY+'/inspection',params={'category':RAW,'inspectionId':baseline['returned']['QI202612001']['inspectionId']})
        check(not wrong,'wrong category cannot return a report')
        out['permissions']={'anonymous':401,'operator':403,'warehouse':403,'manager':200,'planner':200,'quality':200,'wrongCategoryEmpty':True}
        phase(api,primary,replica,'健康',baseline,control,False,out)
        out['browsers'].append(browser_reports(api,baseline,control,102,True))

        replica.guard();replica.execute('STOP REPLICA SQL_THREAD');down_or_paused=True
        _,audit=prove_primary_write(api,primary,'质检放行',
            lambda:api.data('/quality/inspection/pass',dict(inspectionId=control['id'],sampleQuantity=2,qualifiedQuantity=2,unqualifiedQuantity=0,remark='独立主从验收放行')),
            {'quality_inspection':r'^\s*UPDATE\s+quality_inspection\s+SET','quality_inspection_round':r'^\s*INSERT\s+INTO\s+quality_inspection_round\s*\('})
        out['writes'].append(audit)
        gtid=primary.value('SELECT @@GLOBAL.gtid_executed')
        applied=replica.value('SELECT GTID_SUBSET(%s,@@GLOBAL.gtid_executed)',gtid)
        status=replica.one('SHOW REPLICA STATUS')
        sql='SELECT inspection_status FROM quality_inspection WHERE inspection_id=%s'
        out['lag']=dict(gtidSubset=applied,io=status['Replica_IO_Running'],sqlThread=status['Replica_SQL_Running'],
                        directPrimary=primary.value(sql,control['id']),directReplica=replica.value(sql,control['id']))
        check(out['lag']==dict(gtidSubset=0,io='Yes',sqlThread='No',directPrimary='PASSED',directReplica='PENDING'),'genuine replication lag',out['lag'])
        phase(api,primary,primary,'复制滞后',baseline,control,True,out)
        out['browsers'].append(browser_reports(api,baseline,control,101))
        replica.execute('START REPLICA SQL_THREAD');caught_up(primary,replica);down_or_paused=False
        check(read_report(api,primary,replica,'inspection',dict(category=FP,inspectionId=control['id']))[0]['inspectionStatus']=='PASSED','SQL thread recovery')
        out['catchupAfterLag']=102

        replica.guard();down_or_paused=True
        try:replica.execute('SHUTDOWN')
        except pymysql.OperationalError as err:
            if err.args[0] not in (2006,2013):raise
        wait_for(lambda:not has_listener(23807),15,'replica still listening')
        out['outage']={'replicaPort':23807,'acceptingConnections':False}
        records=json.loads(primary.value("SELECT state_json FROM mes_core_runtime_state WHERE state_key='core'"))
        tasks=[t for t in records['inboundTasks'] if t.get('refNo')==control['no'] and t['status']=='待入库']
        check(len(tasks)==1 and int(tasks[0]['quantity'])==6,'release produced exactly one pending receipt')
        task=tasks[0]['id']
        review=api.data('/warehouse/reconciliation/inbound-review',{'taskId':task},WH)
        check(review['allowed'] and review['released']==6,'warehouse revalidated live QC while replica offline')
        slot=api.data('/warehouse/slots/available?category=FINISHED',user=WH)[0]['slotCode']
        _,audit=prove_primary_write(api,primary,'仓管确认入库',
            lambda:api.action(WH,'confirmInbound',taskId=task,slotCode=slot,reviewVersion=review['version']),
            {'inventory_transaction':r'^\s*INSERT\s+INTO\s+inventory_transaction\s*\(',
             'inventory':r'^\s*(UPDATE\s+inventory\s+SET|INSERT\s+INTO\s+inventory\s*\()'})
        out['writes'].append(audit)
        receipt=primary.one("""SELECT t.transaction_no no,t.quantity posted,i.quantity_on_hand book,t.batch_no batch,t.location_code slot
            FROM inventory_transaction t JOIN inventory i ON i.inventory_id=t.inventory_id WHERE t.related_work_order_id=%s AND t.transaction_type='PRODUCT_IN'""",control['workId'])
        check((receipt['no'],receipt['posted'],receipt['book'],receipt['batch'])==('ITQI'+str(control['id']),6,6,control['batch']),'primary warehouse receipt',receipt)
        out['receipt']=dict(receipt,task=task)
        phase(api,primary,primary,'从库停机',baseline,control,True,out)
        out['browsers'].append(browser_reports(api,baseline,control,101))

        restart_replica(stage,replica);caught_up(primary,replica);down_or_paused=False
        check(replica.guard()==original_uuid and replica.value('SELECT @@super_read_only')==1,'same replica restart and protection')
        log_on(replica)
        check(replica.value('SELECT quantity FROM inventory_transaction WHERE transaction_no=%s',receipt['no'])==6,'replicated real primary write')
        phase(api,primary,replica,'恢复追平',baseline,control,True,out)
        out['browsers'].append(browser_reports(api,baseline,control,102))
        out['final']=dict(replicaId=replica.id,primaryId=primary.id,superReadOnly=True,slot=slot,gtid=caught_up(primary,replica))
    finally:
        if down_or_paused:
            restart_replica(stage,replica)
            caught_up(primary,replica)
        for node,original in zip((primary,replica),log_config):
            node.execute("SET GLOBAL general_log=%s",int(original['enabled']))
            node.execute("SET GLOBAL log_output=%s",original['destination'])


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--resume-pending',type=Path,help='Previous incomplete result in this stage, before its control lot was released')
    args=parser.parse_args();report=dict(started=now(),passed=False,phases=[],browsers=[],writes=[])
    try:
        acceptance(args.config,report,args.resume_pending);report['passed']=True
    except Exception as err:
        report['error']=str(err)[:700]
        raise
    finally:
        report['finished']=now()
        args.output.parent.mkdir(parents=True,exist_ok=True)
        args.output.write_text(json.dumps(report,ensure_ascii=False,indent=2,default=str),encoding='utf8')
