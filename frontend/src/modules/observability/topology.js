import {hitRate, reports} from './diagnostics.js'

export const stages=['客户订单','生产计划','工单下达','工序派工','生产报工','质量检验','成品入库']
export const queries={...reports,cache:'工艺路线缓存',graph:'图谱与消息核对',soap:'SOAP 工单追溯',rmi:'RMI 库存参考',assistant:'助手能力查询',monitor:'监控历史采样',board:'运营大屏快照'}

// Keys match the compose service labels. Browser, sockets and the outbox are logical endpoints.
export const layout=[
  ['assistant-runtime',0,0,'助手运行时','Bot','生产协作 · 只读工具'],
  ['assistant-gateway',0,1,'助手网关','MessagesSquare','协作入口 · 权限核验'],
  ['web',0,2,'浏览器','Monitor','当前管理会话'],
  ['ws',0,3,'WebSocket','Radio','业务变更推送'],
  ['file-service',1,0,'文件服务','Files','客户附件和会话图片'],
  ['operations-monitor',1,1,'运行监控','Activity','双节点采样与告警'],
  ['nginx',1,2,'Nginx','Waypoints','统一入口与负载均衡'],
  ['notification-service',1,3,'通知服务','Bell','消费去重与消息投递'],
  ['redis',2,0,'Redis','Layers','跨节点登录态'],
  ['mes-a',2,1,'mes-a','Server','MES 业务节点 A'],
  ['mes-b',2,2,'mes-b','Server','MES 业务节点 B'],
  ['rabbitmq',2,3,'RabbitMQ','MessagesSquare','异步事件分发'],
  ['mysql-primary',3,0,'MySQL 主库','Database','业务写入和强一致查询'],
  ['mysql-replica',3,1,'MySQL 从库','Database','历史查询与 GTID 核验'],
  ['memcached',3,2,'Memcached','Layers','工艺与物料参考缓存'],
  ['graph-sync',3,3,'图谱同步','Workflow','授权订单同步和来源对账'],
  ['inventory-query',4,0,'库存查询','Boxes','仓储对账只读服务'],
  ['integration-service',4,1,'集成服务','Cable','RMI 库存与 SOAP 追溯'],
  ['outbox',4,2,'业务发件箱','Mail','MySQL 事务事件表'],
  ['neo4j',4,3,'Neo4j','Network','订单关系追溯']
].map(([id,col,row,name,icon,role])=>({id,x:14+230*col,y:14+107*row,name,icon,role}))
export const logical=['web','ws','outbox']
export const links=[
  ['web','nginx','M192 263H244'],
  ['nginx','assistant-gateway','M292 228V219Q292 207 280 207H233Q219 207 219 193V170Q219 156 205 156H192'],
  ['assistant-gateway','assistant-runtime','M103 121V84'],
  ['assistant-runtime','mysql-primary','M126 14V11Q126 4 133 4H786Q793 4 793 14',true],
  ['nginx','mes-a','M422 263Q449 263 449 235V181Q449 156 474 156'],
  ['nginx','mes-b','M422 263H474'],
  ['mes-a','redis','M563 121V84'],
  ['mes-b','redis','M511 228V217Q511 205 497 205H474Q463 205 463 194V108Q463 98 476 98H504Q517 98 517 84'],
  ['mes-a','file-service','M502 121Q502 107 483 107H411Q390 107 390 84'],
  ['mes-b','file-service','M532 228Q532 214 516 214H455Q437 214 437 196V75Q437 49 422 49',true],
  ['mes-a','operations-monitor','M474 156H422'],
  ['mes-b','operations-monitor','M474 262Q439 262 439 233V178Q439 156 422 156',true],
  ['mes-a','mysql-primary','M652 156Q676 156 676 133V72Q676 49 704 49'],
  ['mes-b','mysql-primary','M652 263Q690 263 690 225V82Q690 49 704 49'],
  ['mes-a','mysql-replica','M652 156H704'],
  ['mes-b','mysql-replica','M652 263Q678 263 678 240V179Q678 156 704 156'],
  ['mes-a','memcached','M652 156Q676 156 676 180V238Q676 263 704 263'],
  ['mes-b','memcached','M652 263H704'],
  ['mysql-primary','mysql-replica','M793 84V121'],
  ['inventory-query','mysql-primary','M934 49H882'],
  ['integration-service','mysql-primary','M934 156Q908 156 908 131V74Q908 49 882 49'],
  ['mysql-primary','outbox','M858 84Q858 102 877 102H1106Q1121 102 1121 119V249Q1121 263 1112 263'],
  ['outbox','rabbitmq','M1023 298Q1023 317 1004 317H588Q563 317 563 335'],
  ['rabbitmq','notification-service','M474 370H422'],
  ['rabbitmq','graph-sync','M652 370H704'],
  ['graph-sync','neo4j','M882 370H934'],
  ['rabbitmq','ws','M519 405Q519 418 503 418H119Q103 418 103 405'],
  ['ws','web','M103 335V298'],
  ...['mes-a','mes-b'].flatMap((node,i)=>{
    const start=i?'M621 228Q621 210 639 210':'M621 191Q621 210 639 210'
    return [
      [node,'integration-service',start+'H886Q908 210 908 187V178Q908 156 934 156'],
      [node,'inventory-query',start+'H894Q921 210 921 183V66Q921 49 934 49',true],
      [node,'neo4j',start+'H885Q908 210 908 235V345Q908 370 934 370',true],
      [node,'rabbitmq',i?'M563 298V335':'M628 191Q628 201 647 201Q666 201 666 220V306Q666 318 646 318H626Q612 318 612 335',true]
    ]
  })
].map(([from,to,path,secondary=false])=>({from,to,path,secondary,key:from+'>'+to}))

export function queryLinks(r){
  if(!r)return []
  const edges=['web>nginx','nginx>'+r.node]
  if(r.kind==='assistant')return edges
  edges.push(r.node+'>redis')
  for(const target of r.targets||[r.route==='主库'?'mysql-primary':'mysql-replica']){
    edges.push(r.node+'>'+target)
    if(target==='integration-service')edges.push('integration-service>mysql-primary')
  }
  return edges
}

export function eventLinks(record,received){
  if(!record?.eventId)return []
  const edges=['mysql-primary>outbox']
  if(record.status==='PUBLISHED')edges.push('outbox>rabbitmq')
  if(received?.[record.eventId])edges.push('rabbitmq>notification-service')
  return edges
}
export function status(container,stale){
  if(stale)return '采样过期'
  if(!container)return '未采集'
  if(container.state!=='running')return ({exited:'已停止',restarting:'重启中',paused:'已暂停',created:'未启动'})[container.state]||container.state
  if(container.status?.includes('unhealthy'))return '不健康'
  if(container.status?.includes('starting'))return '启动中'
  return container.status?.includes('healthy')?'健康':'运行中'
}
export function businessRows(id,{sample,metrics,latest,records,flow,step,graph,assistant,alerts}){
  const t=sample.totals||{}, g=metrics.graph||{},q=g.queues||{}, b=metrics.broker||{}
  const node=latest.find(r=>r.node===id)
  const key=step?.eventId
  const responses=records.filter(r=>r.node===id)
  const fromDb=route=>records.filter(r=>r.route===route)
  const result={
    web:[['本页查询',records.length],['最近业务',queries[records[0]?.kind]],['浏览器往返',records[0]?.ms,'ms']],
    nginx:[['本页请求',records.length],['MES 节点',new Set(records.map(r=>r.node).filter(n=>n?.startsWith('mes-'))).size],['最近业务',queries[records[0]?.kind]]],
    redis:[['本页鉴权节点',new Set(records.map(r=>r.node).filter(n=>n?.startsWith('mes-'))).size],['历史查询鉴权',records.filter(r=>r.timing?.includes('session;')).length,'次']],
    memcached:[['命中率',hitRate(metrics.cache)],['统计节点',metrics.instanceId],['命中',metrics.cache?.hits],['未命中',metrics.cache?.misses],['回源',metrics.cache?.contentLoads]],
    'mysql-primary':[['客户订单',t.orders,'笔'],['生产工单',t.workOrders,'张'],['库号',metrics.primaryServerId],['本页主库查询',fromDb('主库').length]],
    'mysql-replica':[['复制延迟',sample.lag?.at(-1)?.[1],'秒'],['历史查询',fromDb('从库').length,'次'],['库号',fromDb('从库')[0]?.db],['GTID',metrics.replica?.caughtUpToPrimaryGTID?'已追平':metrics.replica?.state]],
    'inventory-query':[['库存记录',t.stocks,'笔'],['库存物料',t.materials,'种'],['出入库流水',t.movements,'笔']],
    'integration-service':[['追溯工单',flow?.order],['产品',flow?.product],['本页远程查询',records.filter(r=>['soap','rmi'].includes(r.kind)).length,'次']],
    rabbitmq:[['通知待消费',b.notificationReady,'条'],['通知死信',b.deadLetters,'条'],['图谱待消费',q.ready,'条'],['消息服务',b.reachable?'可达':'未确认']],
    'graph-sync':[['已核对订单',g.checkedOrders,'笔'],['待重试',q.retry,'条'],['异常消息',q.invalid,'条'],['来源不符',g.unmatched,'笔']],
    neo4j:[['订单关系',graph?.edgeCount,'条'],['业务节点',graph?.nodeCount,'个'],['核验订单',graph?.order],['同步状态',g.state]],
    'operations-monitor':[['采样节点',latest.length,'个'],['活动告警',alerts],['监控实例',metrics.instanceId]],
    'notification-service':[['最近接收回执',sample.received?Object.keys(sample.received).length:null,'条'],['当前事件',!key?'无事件':sample.received?.[key]?'已接收':'未匹配'],['事件编号',key]],
    'file-service':[['客户附件',sample.fileCounts?.[0],'份'],['共享图片',sample.fileCounts?.[1],'份']],
    'assistant-gateway':[['订单草稿',t.drafts,'份'],['工作台',assistant==null?'未检测':assistant?'可用':'未配置']],
    'assistant-runtime':[['实训业务履历',t.assistantRecords,'条'],['实训工单总数',t.workOrders,'张']],
    outbox:[['业务已发布',t.published,'条'],['当前事件',key],['投递状态',step?.status]],
    ws:[['已认证连接',metrics.authenticatedWebsockets,'个'],['统计节点',metrics.instanceId],['业务范围','计划、派工、报工、质检、入库']]
  }
  if(['mes-a','mes-b'].includes(id))return [['请求 P95',node?.p95==null?null:Math.round(node.p95),'ms'],['累计请求',node?.requests,'次'],['错误',node?.errors,'次'],['本页响应',responses.length,'次'],['最近业务',queries[responses[0]?.kind]]]
  return result[id]||[]
}
