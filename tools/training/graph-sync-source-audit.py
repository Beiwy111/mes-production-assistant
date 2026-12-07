"""Independent MySQL source checks for the two accepted P1 orders."""
from decimal import Decimal


def expected(db, order):
    nodes, edges, numbers = {}, {}, {}
    def node(kind, table, row, pk, fields, business_no=None):
        source = str(row[pk]); key = kind + ':' + source
        props = {dst:row[src] for dst,src in fields.items() if row.get(src) is not None}
        nodes[key] = dict(id=key, kind=kind, source_table=table, source_id=source, properties=props)
        if business_no: numbers[key] = row[business_no]
        return key
    def edge(source, target, kind, table, pk):
        assert source in nodes and target in nodes, (source, target)
        key = f'{kind}:{table}:{pk}'
        assert key not in edges
        edges[key] = dict(id=key, source=source, target=target, type=kind, source_table=table,
                          source_id=str(pk), reliability='CONFIRMED')
    def fields(*names, **renamed):
        return {**{n:n for n in names},**renamed}
    with db.connection() as cx, cx.cursor() as cur:
        cur.execute('START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY')
        def query(sql, args):
            cur.execute(sql, args)
            return list(cur.fetchall())
        def related(table, column, ids, columns):
            if not ids: return []
            placeholders = ','.join(['%s'] * len(ids))
            return query(f'SELECT {columns} FROM {table} WHERE {column} IN ({placeholders})',tuple(ids))
        header, = query('SELECT order_id,order_no,audit_status FROM customer_order WHERE order_id=%s',(order,))
        root = node('Order','customer_order',header,'order_id',fields(status='audit_status'),'order_no')
        items = related('customer_order_item','order_id',[order],'order_item_id,quantity,item_status')
        for i in items:
            idx = node('OrderItem','customer_order_item',i,'order_item_id',fields('quantity',status='item_status'))
            edge(root,idx,'HAS_ITEM','customer_order_item',i['order_item_id'])
        links = related('production_plan_item','order_item_id',[r['order_item_id'] for r in items],'plan_item_id,plan_id,order_item_id')
        ids = {l['plan_id'] for l in links}
        ids.update(r['plan_id'] for r in query('SELECT plan_id FROM production_plan WHERE source_order_id=%s',(order,)))
        for p in related('production_plan','plan_id',ids,'plan_id,plan_status,plan_no'):
            node('Plan','production_plan',p,'plan_id',fields(status='plan_status'),'plan_no')
        for l in links:edge('OrderItem:'+str(l['order_item_id']),'Plan:'+str(l['plan_id']),'PLANNED_AS','production_plan_item',l['plan_item_id'])
        parents = {l['plan_item_id']:l['plan_id'] for l in links}
        works = related('work_order','plan_item_id',parents,'work_order_id,work_order_no,plan_item_id,plan_id,status,planned_quantity,completed_quantity,material_id')
        works = {w['work_order_id']:w for w in works if w['plan_id']==parents[w['plan_item_id']]}
        for w in works.values():
            target=node('WorkOrder','work_order',w,'work_order_id',fields('status','planned_quantity','completed_quantity'),'work_order_no')
            edge('Plan:'+str(w['plan_id']),target,'HAS_WORK_ORDER','work_order',w['work_order_id'])
        dispatches = related('dispatch_task','work_order_id',works,'dispatch_id,dispatch_no,work_order_id,status,step_id,assigned_quantity,completed_quantity')
        for d in dispatches:
            target=node('Dispatch','dispatch_task',d,'dispatch_id',fields('status','step_id','assigned_quantity','completed_quantity'),'dispatch_no')
            edge('WorkOrder:'+str(d['work_order_id']),target,'HAS_DISPATCH','dispatch_task',d['dispatch_id'])
        reports = related('work_report','work_order_id',works,'report_id,report_no,work_order_id,dispatch_id,report_status,completed_quantity,qualified_quantity,unqualified_quantity')
        for r in reports:
            target=node('Report','work_report',r,'report_id',fields('completed_quantity','qualified_quantity','unqualified_quantity',status='report_status'),'report_no')
            edge('WorkOrder:'+str(r['work_order_id']),target,'HAS_REPORT','work_report',r['report_id'])
            if r['dispatch_id']:edge('Dispatch:'+str(r['dispatch_id']),target,'RECORDED_AS','work_report',r['report_id'])
        quality=related('quality_inspection','work_order_id',works,'inspection_id,inspection_no,work_order_id,work_report_id,inspection_result,sample_quantity,qualified_quantity,unqualified_quantity,batch_no,material_id')
        inspections={r['inspection_id']:r for r in quality}
        rounds=related('quality_inspection_round','inspection_id',inspections,'round_id,inspection_id,inspection_no,event_type,inspection_result,sample_quantity,qualified_quantity,unqualified_quantity')
        for q in quality:
            q['revision']=max((r['round_id'] for r in rounds if r['inspection_id']==q['inspection_id']),default=0)
            target=node('Inspection','quality_inspection',q,'inspection_id',fields('sample_quantity','qualified_quantity','unqualified_quantity','revision',status='inspection_result'),'inspection_no')
            edge('WorkOrder:'+str(q['work_order_id']),target,'HAS_INSPECTION','quality_inspection',q['inspection_id'])
            if q['work_report_id']:edge('Report:'+str(q['work_report_id']),target,'REPORT_INSPECTED','quality_inspection',q['inspection_id'])
        for r in rounds:
            if r['inspection_no']!=inspections[r['inspection_id']]['inspection_no']:continue
            target=node('InspectionRound','quality_inspection_round',r,'round_id',fields('event_type','sample_quantity','qualified_quantity','unqualified_quantity',status='inspection_result'))
            edge('Inspection:'+str(r['inspection_id']),target,'HAS_ROUND','quality_inspection_round',r['round_id'])
        repairs=related('quality_repair_link','source_id',inspections,'repair_id,source_id,source_no,dispatch_id,dispatch_no,target_id,target_no,before_round_id,after_round_id')
        for fix in repairs:
            source='Inspection:'+str(fix['source_id']);d='Dispatch:'+str(fix['dispatch_id']);t='Inspection:'+str(fix['target_id'])
            assert numbers[source]==fix['source_no']
            if fix['dispatch_id']:
                assert numbers[d]==fix['dispatch_no']
                edge(source,d,'SENT_FOR_REPAIR','quality_repair_link',fix['repair_id'])
            if fix['target_id']:
                assert numbers[t]==fix['target_no']
                edge(d,t,'REPAIR_RETEST','quality_repair_link',fix['repair_id'])
            if fix['before_round_id'] and fix['after_round_id']:
                edge('InspectionRound:'+str(fix['before_round_id']),'InspectionRound:'+str(fix['after_round_id']),
                     'RETEST_RESULT','quality_repair_link',fix['repair_id'])
        ledger=related('inventory_transaction','related_work_order_id',works,'transaction_id,transaction_no,related_work_order_id,transaction_type,quantity,batch_no,material_id')
        for v in ledger:
            if v['transaction_type']!='PRODUCT_IN':continue
            target=node('Receipt','inventory_transaction',v,'transaction_id',fields('quantity',status='transaction_type'),'transaction_no')
            edge('WorkOrder:'+str(v['related_work_order_id']),target,'HAS_RECEIPT','inventory_transaction',v['transaction_id'])
            for q in quality:
                if (v['transaction_no']=='ITQI'+str(q['inspection_id']) and q['work_order_id']==v['related_work_order_id']
                    and q['batch_no']==v['batch_no'] and q['material_id'] in (None,v['material_id'])
                    and works[q['work_order_id']]['material_id']==v['material_id']):
                    edge('Inspection:'+str(q['inspection_id']),target,'INSPECTED_INBOUND','inventory_transaction',v['transaction_id'])
        cx.commit()
    return nodes,edges,numbers


def verify(db, session, order, page):
    nodes,edges,numbers=expected(db, order)
    g=page['generation'];params=dict(g=g,order=str(order))
    actual=session.run("MATCH (n:BusinessNode {graph_release:$g,scope_order_id:$order,domain:'business_reference'}) RETURN properties(n) AS n",**params).value()
    links=session.run("MATCH (a:BusinessNode)-[e {graph_release:$g,scope_order_id:$order,domain:'business_reference'}]->(b:BusinessNode) "
                      "RETURN {id:e.id,source:a.id,target:b.id,type:type(e),source_table:e.source_table,source_id:e.source_id,reliability:e.reliability} AS edge",**params).value()
    assert {n['id'] for n in actual}==nodes.keys() and len(actual)==len(nodes)==page['nodeCount']
    assert len(links)==len(edges)==page['edgeCount'] and {e['id']:e for e in links}==edges
    assert {e['id']:e for e in page['edges']}==edges
    view={n['id']:n for n in page['nodes']}
    assert view.keys()==nodes.keys() and page['sqlMatched'] and page['syncMode']=='AUTOMATIC'
    for record in actual:
        key=record['id'];expected_node=nodes[key];shown=view[key]
        for name in ('source_table','source_id','kind'):
            assert record[name]==expected_node[name]==shown[name]
        assert shown['properties'].keys()==expected_node['properties'].keys()
        assert record.keys()-{'id','source_table','source_id','kind','key','graph_release','scope_order_id','domain'}==expected_node['properties'].keys()
        for name,val in expected_node['properties'].items():
            if isinstance(val,(int,float,Decimal)):
                assert Decimal(str(record[name]))==Decimal(str(shown['properties'][name]))==Decimal(str(val)),(key,name)
            else:assert record[name]==shown['properties'][name]==val,(key,name)
    return dict(generation=g,fingerprint=page['sourceHash'],nodeCount=len(nodes),edgeCount=len(edges),
                nodes=list(nodes.values()),edges=list(edges.values()),businessNumbers=numbers)
