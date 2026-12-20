<script setup>
import {ref, computed, onMounted, onBeforeUnmount, shallowRef, watch} from 'vue'
import {useRouter,useRoute} from 'vue-router'
import {Play, Square, RefreshCw, Pause, Layers, Bot, Maximize, Minimize, ChevronDown} from 'lucide-vue-next'
import request from '@/utils/request'
import {reports,traceHistory} from './diagnostics'
import {useHost, date, time, eventName} from './lab'
import {layout,logical,queries,stages,queryLinks,eventLinks,status,businessRows} from './topology'
import {deploymentMap,agentEdges,viewGroups} from './deploymentMap'
import SystemMap from './SystemMap.vue'
import AgentTraceStrip from './AgentTraceStrip.vue'
import {useAgentLive} from './useAgentLive'
import NodeDetail from './NodeDetail.vue'

const {sample,error:hostError}=useHost()
const router=useRouter(),route=useRoute()
const view=computed(()=>route.query.view==='agents'?'agents':'core')
const production=computed(()=>view.value==='core')
const full=ref(false),extra=ref('')
function switchView(id){
  if(id!==view.value)router.push({query:{...route.query,tab:'topology',view:id}})
}
function escape(e){
  if(e.key==='Escape'&&!focusId.value)full.value=false
}
watch(view,()=>{
  stop()
  stopReplay()
  extra.value=''
  focusId.value=''
  if(production.value&&!records.value.length&&!busy.value)run()
})
const kind=ref('inventory'),primary=ref(false),busy=ref(false),looping=ref(false)
const records=ref([]),metrics=ref({}),latest=ref([]),alerts=ref(null),error=ref(''),stale=ref(false)
const focusId=ref(''),assistant=ref(null),graph=ref(null),samples=ref([])
const order=ref(''),playing=ref(false),stage=ref(0),pinned=shallowRef(null)
const controller=new AbortController(),signal=controller.signal
const config={signal,silent:true,timeout:12000}
const current=computed(()=>records.value[0])
const flows=computed(()=>sample.value.flows||[])
const flow=computed(()=>pinned.value||flows.value.find(r=>r.order===order.value)||
  flows.value.find(f=>samples.value.some(r=>r.workOrderNo===f.order)&&f.steps[7])||flows.value[0])
const step=computed(()=>flow.value?.steps[stage.value])
const synced=computed(()=>!busy.value&&!error.value&&stage.value===7&&current.value?.verifiedReceipt===step.value?.receipt&&!!step.value?.receipt)
const event=computed(()=>[...eventLinks(step.value,sample.value.received),...(synced.value?['graph-sync>neo4j']:[])])
const pushed=ref(null)
const live=computed(()=>[...queryLinks(error.value||busy.value?null:current.value),...(pushed.value?['rabbitmq>ws','ws>web']:[])])
const containers=computed(()=>[...sample.value.containers||[],...sample.value.related||[]])
const running=computed(()=>containers.value.filter(c=>c.state==='running').length)
let timer,poll,sampling=false,playTimer,pushTimer
function onPush({detail}){
  if(detail?.type!=='business.changed'||!detail.eventId)return
  pushed.value=detail
  clearTimeout(pushTimer)
  pushTimer=setTimeout(()=>{pushed.value=null},8000)
}
async function sampleOps(){
  if(sampling)return
  sampling=true
  try {
    const [ops,h]=await Promise.all([request.get('/training/operations',config),
      request.get('/training/operations/history',{...config,params:{hours:1}})])
    metrics.value=ops
    latest.value=h.latest
    stale.value=false
    const alarms=await request.get('/training/operations/alerts',{...config,params:{status:'ACTIVE',limit:50}})
    alerts.value=alarms.length
  }catch{stale.value=true}finally{sampling=false}
}
async function loadContext(){
  const get=url=>request.get(url,config).catch(()=>null)
  const [list,state]=await Promise.all([get('/training/graph/samples'),get('/assistant-workbench/status')])
  samples.value=list||[]
  assistant.value=state?.available??null
  if(list?.length){
    const data=await get('/training/graph/'+list[0].orderId)
    if(data)graph.value={order:list[0].orderNo,nodeCount:data.nodeCount,edgeCount:data.edgeCount}
  }
}
async function inspect(type,f){
  if(reports[type])return traceHistory(request,type,signal,primary.value)
  const started=performance.now()
  let meta
  async function send(url,params={},method='get'){
    return request({...config,url,params,method,transformResponse:[...request.defaults.transformResponse,(body,h)=>{
      meta={traceId:h['x-trace-id'],node:h['x-mes-instance'],gateway:/^nginx\b/i.test(h.server)?'Nginx':'统一入口'}
      return body
    }]})
  }
  function receipt(route,count,targets,extra={}){
    return {...meta,kind:type,ms:Math.round(performance.now()-started),route,count,targets,...extra}
  }
  if(type==='cache'){
    const data=await send('/training/operations/cache-probe',{},'post')
    if(typeof data?.second?.hit!=='boolean')throw new Error()
    return receipt(data.second.hit?'缓存命中':'缓存未命中',data.second.routes,
      ['memcached',...(!data.first.hit||!data.second.hit?['mysql-primary']:[])])
  }
  if(type==='assistant'){
    const data=await send('/assistant-workbench/status')
    assistant.value=data.available
    return receipt(data.available?'工作台可用':'未配置',Object.keys(data.capabilities||{}).length,[],{node:'assistant-gateway'})
  }
  if(type==='monitor'){
    const data=await send('/training/operations/history',{hours:1})
    return receipt('历史采样',data.points.length,['operations-monitor'])
  }
  if(type==='board'){
    const data=await send('/mes/dashboard/command-center')
    return receipt('大屏订单',data.summary.orderCount,['mysql-primary'])
  }
  if(type==='rmi'){
    if(!f?.material)throw new Error('未找到该工单产品的库存参考')
    const data=await send('/training/inventory-reference',{materialCode:f.material})
    return receipt('RMI · '+f.material,data.rows.length,['integration-service'])
  }
  if(type==='soap'){
    if(!f)throw new Error('暂无可追溯工单')
    const data=await send('/training/work-order-trace',{workOrderNo:f.order})
    if(data.workOrder.workOrderNo!==f.order)throw new Error('返回工单不匹配')
    return receipt('SOAP · '+f.order,data.reports.length+data.inspections.length+data.receipts.length,['integration-service'])
  }
  if(type==='orderGraph'){
    const one=samples.value.find(s=>s.workOrderNo===f.order&&s.orderNo===f.steps[1]?.ref)
    if(!one)return inspect('soap',f)
    const data=await send('/training/graph/'+one.orderId)
    graph.value={order:one.orderNo,nodeCount:data.nodeCount,edgeCount:data.edgeCount}
    const source=f.steps[7]?.receipt
    const verified=data.syncMode==='AUTOMATIC'&&data.sqlMatched===true&&source&&
      data.nodes.some(n=>n.kind==='Receipt'&&String(n.source_id)===String(source))
    return receipt('图谱核对 · '+f.order,data.edgeCount,['mysql-primary','neo4j'],{verifiedReceipt:verified?source:null})
  }
  const data=await send('/training/operations')
  metrics.value=data
  const targets=[]
  if(data.graph?.reachable)targets.push('neo4j')
  if(data.broker?.reachable||data.graph?.queues)targets.push('rabbitmq')
  if(data.primaryServerId)targets.push('mysql-primary')
  return receipt(data.graph?.state==='HEALTHY'?'图谱一致':data.graph?.state||'未确认',data.graph?.checkedOrders??'—',targets)
}
async function run(index=0){
  if(busy.value)return
  if(!index)stopReplay()
  busy.value=true
  error.value=''
  try{
    const type=index?[null,'orderGraph','rmi','soap','orderGraph','soap','soap','orderGraph'][index]:kind.value
    const row=await inspect(type,flow.value)
    if(signal.aborted)return
    records.value=[{...row,time:time(Date.now()),label:index?stages[index-1]+' · '+(queries[row.kind]||'订单图谱'):queries[row.kind]},...records.value].slice(0,20)
  }catch(e){error.value=e.message||'本次查询失败';stop();playing.value=false}
  finally{busy.value=false}
  if(looping.value&&!signal.aborted)timer=setTimeout(()=>run(),2700)
}
function stop(){looping.value=false;clearTimeout(timer)}
function stopReplay(){
  clearTimeout(playTimer)
  playing.value=false
  stage.value=0
  pinned.value=null
}
function pause(){clearTimeout(playTimer);playing.value=false}
async function play(index,auto){
  stop()
  pause()
  if(!flow.value?.steps[index]||busy.value)return
  pinned.value=flow.value
  playing.value=auto
  stage.value=index
  await run(index)
  if(playing.value&&!signal.aborted){
    const next=Object.keys(flow.value.steps).map(Number).find(n=>n>index)
    if(next)playTimer=setTimeout(()=>play(next,true),2800)
    else pause()
  }
}
function replay(){
  const next=Object.keys(flow.value.steps).map(Number).find(n=>n>stage.value)
  if(!next)pinned.value=null
  play(next||1,true)
}
function selectOrder(e){stopReplay();order.value=e.target.value;error.value=''}
onMounted(()=>{
  window.addEventListener('mes:command-center-refresh',onPush)
  document.addEventListener('keydown',escape,true)
  sampleOps()
  loadContext()
  if(production.value)run()
  poll=setInterval(sampleOps,15000)
})
onBeforeUnmount(()=>{
  document.removeEventListener('keydown',escape,true)
  window.removeEventListener('mes:command-center-refresh',onPush)
  stop();stopReplay();clearInterval(poll);clearTimeout(pushTimer);controller.abort()
})

const core=computed(()=>layout.map(n=>{
  const container=sample.value.containers?.find(c=>c.service===n.id)
  const rows=businessRows(n.id,{sample:sample.value,metrics:metrics.value,latest:latest.value,records:records.value,
    flow:flow.value,step:step.value,graph:graph.value,assistant:assistant.value,alerts:alerts.value})
  const state=logical.includes(n.id)?'逻辑节点':!hostError.value&&container?.state==='running'&&
    sample.value.probes?.[n.id]?.reachable===false?'接口异常':status(container,hostError.value)
  const [title,value,unit='']=rows[0]
  const ok=logical.includes(n.id)||['运行中','健康'].includes(state)
  return {...n,rows,container,status:state,probe:sample.value.probes?.[n.id],
    note:ok?(value==null?n.role:[n.id==='integration-service'?'工单':title,value,unit].join(' ').trim()):state}
}))
const map=computed(()=>deploymentMap(core.value,sample.value,!!hostError.value))
const groups=computed(()=>viewGroups(map.value.groups,view.value))
const realtime=ref(true)
const tracking=computed(()=>!production.value&&realtime.value)
const {run:agentRun,runs:recentRuns,trace,edges:actual,diagram:agentDiagram,at:observedAt,
  pinned:pinRun,error:streamError,refresh:retryTrace}=useAgentLive(tracking,computed(()=>groups.value[0]),core)
const traceProps=computed(()=>({run:agentRun.value,trace:trace.value,runs:recentRuns.value,
  at:observedAt.value,pinned:pinRun.value,error:streamError.value}))
const mainGroup=computed(()=>tracking.value?agentDiagram.value:groups.value[0])
const mainEdges=computed(()=>tracking.value?actual.value:map.value.edges)
const related=computed(()=>groups.value.slice(1))
const expanded=computed(()=>related.value.find(g=>g.id===extra.value))
const nodes=computed(()=>map.value.groups.flatMap(g=>g.nodes))
const links=computed(()=>tracking.value?[...map.value.edges.filter(e=>!['SUP','chat-gateway'].includes(e.from)),...actual.value]:
  [...map.value.edges,...agentEdges(sample.value.agents)])
const selected=computed(()=>mainGroup.value.nodes.find(n=>n.id===focusId.value)||nodes.value.find(n=>n.id===focusId.value))
const neighbors=computed(()=>nodes.value.filter(n=>links.value.some(l=>
  l.from===n.id&&l.to===focusId.value||l.to===n.id&&l.from===focusId.value)))
</script>
<template>
<Teleport to="body" :disabled="!full">
<div class="lab topology" :class="{full}">
  <section>
    <header>
      <div class="views" role="group" aria-label="拓扑视图">
        <button type="button" :aria-pressed="production" @click="switchView('core')"><Layers/>生产执行</button>
        <button type="button" :aria-pressed="!production" @click="switchView('agents')"><Bot/>多 Agent 助手</button>
      </div>
      <div class="actions">
        <small>全部容器 {{sample.containers?running+' / '+containers.length:'—'}} 运行 · {{time(sample.at)}}</small>
        <button class="screen" type="button" @click="full=!full"><component :is="full?Minimize:Maximize"/>{{full?'退出全屏':'全屏'}}</button>
      </div>
    </header>
    <div v-if="stale||hostError" class="warn strip">{{hostError||'集群采样失败 · 显示上次快照'}}</div>
    <div v-if="production" class="strip">
      <h3>生产执行与业务服务</h3>
      <div class="actions">
        <select v-model="kind" aria-label="业务查询" :disabled="busy||playing" @change="stopReplay">
          <option v-for="(label,key) in queries" :key="key" :value="key">{{label}}</option>
        </select>
        <el-checkbox v-if="reports[kind]&&!playing" v-model="primary" :disabled="busy">指定主库</el-checkbox>
        <el-button :loading="busy&&!playing" :disabled="looping||playing" @click="run()"><RefreshCw/>查询一次</el-button>
        <el-button v-if="looping" @click="stop"><Square/>停止</el-button>
        <el-button v-else type="primary" :disabled="busy||playing" @click="looping=true;run()"><Play/>连续查询</el-button>
      </div>
    </div>
    <div v-if="!production" class="monitor-mode">
      <div class="views">
        <button type="button" :aria-pressed="realtime" @click="realtime=true">实时跟踪</button>
        <button type="button" :aria-pressed="!realtime" @click="realtime=false">历史回放</button>
      </div>
      <AgentTraceStrip v-if="tracking" header v-bind="traceProps" @pin="pinRun=$event" @retry="retryTrace"/>
    </div>
    <SystemMap :key="view+tracking" :group="mainGroup" :edges="mainEdges" :agents="sample.agents"
      :tracking="tracking" :live="live" :events="event" :focus-id="focusId" @select="focusId=$event"/>
    <AgentTraceStrip v-if="tracking" v-bind="traceProps" @select="focusId=$event"/>
    <footer v-if="!production">
      <div v-if="tracking" class="key"><span>执行中</span><span class="returned">已完成</span><span class="stopped">失败 / 中止 / 未确认</span></div>
      <div v-else class="key"><span class="calls">Agent 历史调用</span><span>服务依赖</span></div>
      <span>{{groups[0].nodes.length}} 个节点</span>
    </footer>
    <template v-else>
    <footer>
      <div class="key"><span>本次查询</span><span>历史事件</span><span>服务依赖</span></div>
      <strong v-if="error" role="alert">{{error}}</strong>
      <b v-else-if="busy">正在查询{{stage?stages[stage-1]:queries[kind]}}…</b>
      <b v-else-if="current">{{current.node}} → {{current.route}} {{current.db}}　{{current.count}} 条 · {{current.ms}} ms</b>
      <router-link v-if="pushed" :to="{path:'/system/operations',query:{tab:'logs',eventId:pushed.eventId}}">实时推送 · {{eventName(pushed.eventType)}} →</router-link>
    </footer>
    <div class="strip">
      <div class="actions">
        <strong>工单流程</strong>
        <select :value="flow?.order" :disabled="busy" aria-label="回放工单" @change="selectOrder">
          <option v-for="f in flows" :key="f.order" :value="f.order">{{f.order}}</option>
        </select>
        <small v-if="flow">{{flow.product}} · 完工 {{flow.done}} / {{flow.qty}} 台</small>
        <small v-else>暂无工单采样</small>
      </div>
      <div class="actions">
        <el-button v-if="stage" :disabled="busy" @click="stopReplay">退出回放</el-button>
        <el-button v-if="playing" @click="pause"><Pause/>暂停</el-button>
        <el-button v-else type="primary" :disabled="busy||!flow" @click="replay"><Play/>{{stage&&flow?.steps[stage+1]?'继续回放':'回放全流程'}}</el-button>
      </div>
    </div>
    <div class="stages">
      <button v-for="(label,i) in stages" :key="label" type="button" :disabled="busy||!flow?.steps[i+1]"
        :aria-pressed="stage===i+1" :class="{missing:!flow?.steps[i+1],passed:stage>i+1&&flow?.steps[i+1]}" @click="play(i+1,false)">
        <strong>{{label}}</strong><small>{{flow?.steps[i+1]?flow.steps[i+1].count+' 笔':'暂无记录'}}</small>
      </button>
    </div>
    <footer v-if="step">
      <span>{{date(step.at)}} · {{step.ref}}</span>
      <span v-if="step.eventId">{{step.published?'已发布':step.status}} · {{sample.received?.[step.eventId]?'通知已接收':'未匹配通知回执'}}{{synced?' · 图谱入库记录已核对':''}}</span>
      <router-link v-if="step.eventId" :to="{path:'/system/operations',query:{tab:'logs',eventId:step.eventId}}">事件日志 →</router-link>
      <span v-else>业务记录 · 无关联事件</span>
    </footer>
    </template>
  </section>
  <section v-if="related.length">
    <div class="strip deployments">
      <h3>关联部署</h3>
      <button v-for="g in related" :key="g.id" :aria-expanded="expanded===g"
        :aria-label="(expanded===g?'收起':'展开')+g.title" type="button" @click="extra=expanded===g?'':g.id">
        {{g.title}} <small>{{g.total?g.online+' / '+g.total:g.nodes.length}}</small><ChevronDown/>
      </button>
    </div>
    <SystemMap v-if="expanded" :key="expanded.id" :group="expanded" :edges="map.edges"
      :live="live" :events="event" :focus-id="focusId" @select="focusId=$event"/>
  </section>
  <section v-if="production">
    <header><h3>最近业务请求</h3><router-link to="/system/distributed?tab=trace">请求全链路追踪 →</router-link></header>
    <div class="scroll"><table><thead><tr><th>时间</th><th>业务</th><th>处理节点</th><th>实际读库 / 结果</th><th>返回</th><th>往返</th><th>请求编号 · 查看日志</th></tr></thead>
      <tbody><tr v-for="(r,i) in records" :key="r.traceId||i"><td>{{r.time}}</td><td>{{r.label}}</td><td>{{r.node}}</td><td>{{r.route}} {{r.db}}</td><td>{{r.count}} 条</td><td>{{r.ms}} ms</td><td><router-link v-if="r.traceId" :to="{path:'/system/operations',query:{tab:'logs',traceId:r.traceId}}"><code>{{r.traceId}}</code></router-link><span v-else>未返回</span></td></tr></tbody>
    </table></div>
  </section>
  <NodeDetail v-if="selected" :node="selected" :at="sample.at" :neighbors="neighbors" :flow="flow" :records="records"
    @close="focusId=''" @select="focusId=$event"/>
</div>
</Teleport>
</template>
<style scoped>
.topology.full{position:fixed;inset:0;overflow:auto;overscroll-behavior:contain;z-index:1900;align-content:start;background:#f6f8fc;padding:14px;font-family:var(--mes-workspace-font-sans,system-ui,sans-serif)}
.views,.views button,.screen,.deployments button{display:flex;align-items:center;gap:7px}
.views{background:#f0f3f9;padding:4px;border-radius:8px;gap:2px}
.views button,.screen,.deployments button{cursor:pointer;border:1px solid transparent;padding:0 14px;height:34px;border-radius:6px;font:inherit;color:#52637e;background:transparent}
.views button{font-size:15px;font-weight:500}
.views svg,.deployments svg{width:16px;height:16px}
.views button[aria-pressed=true]{background:#fff;color:#234eda;border-color:#d8e2f6;box-shadow:0 1px 3px #293d6712}
.views button:last-child[aria-pressed=true]{color:#6533bb;border-color:#ded5fa}
.topology .deployments{justify-content:flex-start}
.deployments button,.screen{border-color:#dce4ef;padding:0 10px}
.deployments button[aria-expanded=true],.deployments button:hover,.screen:hover{color:#234eda;border-color:#bbcbed;background:#f5f8ff}
.deployments button[aria-expanded=true] svg{transform:rotate(180deg)}
@media(max-width:650px){.views button{padding:0 7px;font-size:14px}.key{flex-wrap:wrap}}

.topology section>header,.topology section>footer,.topology .strip{padding:10px 16px}
.topology .actions{gap:8px}
.key{display:flex;align-items:center;gap:16px}
.key span:before{content:"";display:inline-block;vertical-align:middle;width:20px;margin-right:6px;border-top:4px solid #235fee}
.key span:nth-child(2):before{border-color:#e57514}
.key .calls:before{border-color:#7746db}
.monitor-mode{display:flex;align-items:center;flex-wrap:wrap;gap:16px;padding:10px 16px;border-bottom:1px solid #dee6f3}
.topology .key span.returned:before{border-color:#008c74}
.topology .key span.stopped:before{border-top:3px solid #c65836}
.key span:last-child:before{border-top:2px dashed #98abc6}
.stages{display:grid;grid-template-columns:repeat(7,minmax(0,1fr));gap:18px;padding:0 16px 12px}
.stages button{background:#f5f9ff;border:1px solid #d5e3f8;color:#203958;font:inherit;padding:8px 2px;position:relative;border-radius:7px;cursor:pointer}
.stages button:after{content:"→";position:absolute;left:100%;top:50%;width:20px;transform:translateY(-50%);color:#7696c4}
.stages button:last-child:after{display:none}
.stages button.passed{background:#edf9f6;border-color:#a2d5c9;color:#086c5f}
.stages button.passed:after{color:#008775;font-weight:700}
.stages button[aria-pressed=true]{border-color:#e78d23;background:#fff5e6;color:#9a4a09;box-shadow:inset 0 -3px #f7ad45}
.stages button.missing{background:#fafbfc;color:#778799;border-style:dashed;cursor:default}
.stages button:hover:not(:disabled){border-color:#3875da}
.stages small{margin-top:3px;font-size:12px}
@media(max-height:840px){
  .topology section>header,.topology section>footer,.topology .strip{padding:6px 12px}
  .stages{padding:0 12px 7px}
  .stages button{padding:6px 0}
  .stages small{margin:0}
}
@media(max-width:950px){.stages{grid-template-columns:repeat(auto-fit,minmax(90px,1fr));gap:7px}.stages button:after{display:none}}
</style>
