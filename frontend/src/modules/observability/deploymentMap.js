import {layout,links,status} from './topology.js'

export const experts={
  ORDER:'订单计划',SUPPLY:'采购库存',PRODUCTION:'生产调度',
  AFTERSALES:'售后追溯',QUALITY:'质量检测',EQUIPMENT:'设备保障'
}
const modules={
  'mes-dify-local':['dify','Dify 编排与执行','Workflow'],
  'mes-compreface-face-isolated':['face','人脸识别与考勤','ScanFace'],
  'mes-graph-local':['knowledge','知识检索与图谱','Network'],
  'mes-knowledge-local':['knowledge','知识检索与图谱','Network'],
  'mes-ingestion-local':['knowledge','知识检索与图谱','Network'],
  'mes-cloud-check18':['cloud','云部署验收','Cloud'],
  'mes-trace-check-1220':['trace','链路追踪验证','Activity'],
  'mes-standalone':['standalone','独立验证容器','Boxes']
}
const roles={
  'knowledge-api':'知识检索 API','chat-gateway':'本机助手网关','agent-runtime':'Agent 运行时','vision-api':'YOLO 缺陷检测',
  api:'应用接口',web:'工作台页面',worker:'异步任务',worker_beat:'任务调度',sandbox:'代码沙箱',local_sandbox:'本地沙箱',
  nginx:'请求接入',db_postgres:'应用数据库',weaviate:'向量存储',redis:'缓存与队列',plugin_daemon:'插件执行',
  agent_backend:'智能体后端',api_websocket:'实时消息',ssrf_proxy:'出站代理',agent_ssrf_proxy:'智能体代理',
  'compreface-core':'识别推理','compreface-admin':'人脸应用管理','compreface-postgres-db':'识别数据存储',
  'compreface-api':'识别接口','compreface-fe':'识别控制台',init_permissions:'权限初始化',init_plugin_permissions:'插件权限初始化',
  qdrant:'知识向量库',edge:'边缘入口'
}
// Put the ingress at the outside edge and cluster consumers with the
// backing services declared by the project. Unrecognized services stay visible.
const difyOrder=['nginx','api','web','api_websocket','init_permissions',
  'agent_backend','agent_ssrf_proxy','plugin_daemon','db_postgres','worker_beat',
  'sandbox','local_sandbox','ssrf_proxy','weaviate','redis','init_plugin_permissions','worker']

export const edge=(from,to,extra={})=>({from,to,key:from+'>'+to,...extra})
export const callKey=c=>(c.wave>3?'agent-runtime':'SUP')+'>'+c.role
export const waveName=w=>w===4?'设备协查':w===5?'质量复核':'第 '+w+' 批'
export const sourceName=s=>s==='training'?'实训':'本机 MES'
export const callLabel=c=>c.wave>3?waveName(c.wave):experts[c.role]
export function agentEdges(agents,run,wave){
  const totals=agents?.counts
  const all=[...Object.keys(experts).map(id=>['SUP',id,id]),
    ['agent-runtime','EQUIPMENT','assist'],['agent-runtime','QUALITY','review']]
  return all.map(([from,to,key])=>{
    const value=(totals?.training?.[key]||0)+(totals?.local?.[key]||0)
    const call=run?.calls.find(c=>callKey(c)===from+'>'+to&&(!wave||wave===c.wave))
    const active=run?!!call:!!value
    const tag=from==='agent-runtime'?(to==='QUALITY'?'复核 ':'协查 '):''
    return edge(from,to,{active,label:call?call.ms+' ms':active?tag+value+' 次':''})
  })
}
function staff(agents){
  const rows=Object.entries(experts).map(([id,name],i)=>{
    const a=agents?.counts?.local?.[id]||0,b=agents?.counts?.training?.[id]||0
    const count=agents?a+b:null
    return {id,name:name+' Agent',x:i<3?62:886,y:16+i%3*105,icon:'Bot',role:'Dify 专家 · '+id,
      status:count?'有成功记录':agents?'未匹配调用':'未采集',note:count==null?'未采集':'总协调调用 '+count+' 次',
      rows:[['实训 · 调用成功',agents?b:null,'次'],['本机 MES · 调用成功',agents?a:null,'次'],
        ...(['QUALITY','EQUIPMENT'].includes(id)?[['本机 MES · '+(id==='QUALITY'?'质量复核':'设备协查'),
          agents?agents.counts.local?.[id==='QUALITY'?'review':'assist']||0:null,'次']]:[])]}
  })
  const total=agents?rows.reduce((n,r)=>n+r.rows[0][1]+r.rows[1][1],0):null
  rows.push({id:'SUP',name:'总协调 Agent',x:474,y:121,icon:'Workflow',role:'Dify · 专家任务编排',
    status:total?'有成功记录':agents?'未匹配调用':'未采集',note:agents?'专家调用 '+total+' 次':'未采集',
    rows:[['采样范围','每套环境最近 1000 次成功运行'],...rows.map(r=>[experts[r.id],agents?r.rows[0][1]+r.rows[1][1]:null,'次'])]})
  for(const n of rows){
    const recent=agents?.examples.find(r=>n.id==='SUP'||r.calls.some(c=>c.role===n.id))
    if(recent)n.rows.push(['最近匹配',sourceName(recent.source)+' · '+new Date(recent.at).toLocaleString('zh-CN')],
      ['调用批次',recent.calls.filter(c=>n.id==='SUP'||c.role===n.id).map(c=>callLabel(c)+' '+c.ms+' ms').join(' / ')])
  }
  return rows
}

export function deploymentMap(core,sample,stale){
  const groups=new Map()
  const edges=[...links]
  function group(id,title,icon){
    if(!groups.has(id))groups.set(id,{id,title,icon,nodes:[]})
    return groups.get(id)
  }
  group('core','生产执行与业务服务','Layers').nodes=core
  const agents=group('agents','多 Agent 智能助手','Bot')
  agents.nodes=staff(sample.agents)
  for(const [id,target,title,icon] of [
    ['chat-gateway','agents'],['agent-runtime','agents'],['knowledge-api','knowledge','知识检索与图谱','Network'],
    ['vision-api','vision','视觉质检','ScanEye']
  ]){
    const probe=sample.probes?.[id]
    const state=stale?'采样过期':!probe?'未采集':probe.reachable?'接口可达':'未确认'
    const n={id,name:roles[id],role:id,probe,status:state,icon:'Cable',note:probe?.reachable&&!stale?
      ':'+probe.port+' · '+probe.ms+' ms':state,rows:[['接口用途',roles[id]],['本机端口',probe?.port],['响应耗时',probe?.ms,'ms']]}
    if(target==='agents'){n.x=474;n.y=id==='agent-runtime'?226:16}
    if(id==='agent-runtime'){
      n.role='本机 Agent 运行时 · A2A 质量协作'
      n.rows.push(['本机 MES · 完整协查复核',sample.agents?sample.agents.counts.local?.review||0:null,'次'])
    }
    group(target,title,icon).nodes.push(n)
  }
  edges.push(edge('chat-gateway','SUP'),edge('SUP','agent-runtime',{bridge:true}))
  const known=new Set(core.map(n=>n.container?.name))
  const extras=[...(sample.related||[]),...(sample.containers||[]).filter(c=>!known.has(c.name))]
  for(const c of extras){
    const g=group(...(modules[c.project]||[c.project,c.project.replace(/^mes-/,'')+' · 部署','Boxes']))
    const service=layout.find(n=>n.id===c.service)
    const name=c.service==='neo4j'?(c.project==='mes-ingestion-local'?'文档图谱':'业务关系图'):
      roles[c.service]||service?.name||c.service
    const state=status(c,stale)
    const rows=[['业务用途',name],['部署项目',c.project],['服务标识',c.service]]
    if(g.id==='face')rows.push(['实训库绑定记录',sample.totals?.faceBindings,'条'])
    if(g.id==='dify')rows.push(['实训助手订单草稿',sample.totals?.drafts,'份'])
    g.nodes.push({id:c.name,name,icon:service?.icon||g.icon,role:c.service,status:state,rows,container:c,
      note:['运行中','健康'].includes(state)?c.service+' · '+(c.cpu||state):state+' · '+c.service})
    for(const dep of c.depends||[]){
      for(const t of extras.filter(t=>t.project===c.project&&t.service===dep))edges.push(edge(c.name,t.name))
    }
  }
  const dify=extras.find(c=>c.project==='mes-dify-local'&&c.service==='nginx')
  if(dify)for(const id of ['assistant-gateway','chat-gateway'])edges.push(edge(id,dify.name,{cross:true}))
  const order=['core','agents','dify','knowledge','vision','face','cloud','trace','standalone']
  const list=[...groups.values()].sort((a,b)=>(order.indexOf(a.id)>>>0)-(order.indexOf(b.id)>>>0))
  for(const g of list){
    const cols=Math.min(g.nodes.length,5)
    if(g.id==='dify')g.nodes.sort((a,b)=>(difyOrder.indexOf(a.role)>>>0)-(difyOrder.indexOf(b.role)>>>0))
    if(!['core','agents'].includes(g.id))g.nodes=g.nodes.map((n,i)=>({...n,
      x:14+(i%cols)*230,y:14+Math.floor(i/cols)*107}))
    g.width=g.id==='agents'?1126:206+230*(cols-1)
    g.height=40+Math.max(...g.nodes.map(n=>n.y))+84
    g.online=g.nodes.filter(n=>n.container?.state==='running').length
    g.total=g.nodes.filter(n=>n.container).length
  }
  return {groups:list,edges}
}

// Only the selected topology and its supporting deployments are mounted.
export function viewGroups(groups,view){
  const isAgent = id => ['agents','dify','knowledge'].includes(id)
  return groups.filter(group => isAgent(group.id) === (view === 'agents'))
}

export function connector(a,b){
  const dx=b.x-a.x,dy=b.y-a.y
  if(Math.abs(dx)>=178){
    const x=a.x+(dx>0?178:0),y=a.y+35,end=b.x+(dx>0?0:178),mid=(x+end)/2
    return 'M'+x+' '+y+' C'+mid+' '+y+' '+mid+' '+(y+dy)+' '+end+' '+(y+dy)
  }
  const x=a.x+89,y=a.y+(dy>0?70:0),end=b.y+(dy>0?0:70),mid=(y+end)/2
  return 'M'+x+' '+y+' C'+x+' '+mid+' '+(x+dx)+' '+mid+' '+(x+dx)+' '+end
}

// Route long Compose links through the open gutters between cards.
export function dependencyPath(a,b){
  const dx=b.x-a.x,dy=b.y-a.y
  if(Math.abs(dx)<=230&&Math.abs(dy)<=107)return connector(a,b)
  const side=Math.sign(dx)||1
  const end=b.x+89
  if(!dy){
    const y=a.y+(a.y>14?-14:86)
    const port=a.y+(a.y>14?0:70)
    return 'M'+(a.x+89)+' '+port+' V'+y+' H'+end+' V'+port
  }
  const x=a.x+(side>0?178:0)
  const bend=x+side*(dx?25:9)
  const port=b.y+(dy>0?0:70)
  return 'M'+x+' '+(a.y+35)+' H'+bend+' V'+(port-Math.sign(dy)*16)+' H'+end+' V'+port
}
