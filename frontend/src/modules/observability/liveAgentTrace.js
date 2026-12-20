import {edge,experts} from './deploymentMap.js'

const states={RUNNING:'处理中',COMPLETED:'已完成',FAILED:'失败',CANCELLED:'已取消',UNKNOWN:'未收到结果'}
const isExpert=id=>Object.hasOwn(experts,id)
const key=t=>t.agentId+':'+(t.taskId||'')
export const stateName=s=>states[s]||'待确认'
export const clockText=t=>t?new Date(t).toLocaleTimeString('zh-CN',{hour12:false}):'—'
// Render a compact text excerpt only. The detail drawer retains the source
// summary, including its trace references and any partial-result caveats.
export function excerpt(value){
  let text=(value||'').trim()
  // The bounded gateway excerpt can end halfway through a JSON object.
  // Only unwrap a complete string, retaining any qualifications in the text.
  const field=text.match(/^\{\s*"summary"\s*:\s*("(?:[^"\\]|\\.)*")/)
  if(field)try{text=JSON.parse(field[1])}catch{/* Keep the original excerpt. */}
  return text.replace(/\b(?:queryRef|runRef)\s*[:：]?\s*`?(?:[a-f0-9-]{36}|[a-f0-9]{8}…)`?\s*[,，]?\s*/gi,'')
    .replace(/（\s*）/g,'').replace(/(^|\n)\s*#{1,6}\s+/g,'$1').replace(/\*\*|`/g,'').trim()
}

export function projectRun(run){
  if(!run||run.invalidated)return {calls:[],phase:run?stateName(run.status)+' · 证据已失效':'等待提问'}
  const events=[...(run.events||[])].sort((a,b)=>a.seq-b.seq)
  const tasks=new Map((run.tasks||[]).filter(t=>isExpert(t.agentId)).map(t=>[key(t),t]))
  const calls=new Map()
  let finished=0
  let phase=run.supervisorStarted?'总协调处理中':'已受理'
  for(const e of events){
    if(e.agentId==='SUP'){
      if(e.kind==='PLAN_CONFIRMED')phase='计划已确认'
      if(e.kind==='SUMMARIZING')phase='总协调汇总中'
      continue
    }
    if(!isExpert(e.agentId))continue
    const id=key(e)
    if(e.kind==='AGENT_STARTED'&&!calls.has(id)){
      const via=e.toolId==='EQUIPMENT_ASSIST'||e.toolId==='QUALITY_REVIEW'
      const name=via?(e.toolId==='QUALITY_REVIEW'?'质量复核':'设备协查'):experts[e.agentId]
      calls.set(id,{id,role:e.agentId,name,seq:e.seq,no:calls.size+1,at:e.at,via,
        from:via?'assistant-runtime':'SUP',status:e.status,detail:e.detail})
      phase='专家协作中'
    }
    const call=calls.get(id)
    if(!call)continue
    if(e.kind==='HANDOFF'&&e.toAgent===e.agentId&&isExpert(e.fromAgent)){
      call.upstream=[...new Set([...(call.upstream||[]),e.fromAgent])]
    }
    if(e.kind==='STEP_STARTED'||e.kind==='STEP_COMPLETED')call.step=e.label
    if(e.kind==='AGENT_COMPLETED'){
      call.finishOrder??=++finished
      call.status=e.status
      call.end=e.at
      call.detail=e.detail
    }
  }
  // Some older workflows only publish task receipts. No start event means
  // no inferred sequence, caller or animated edge.
  for(const t of tasks.values())if(!calls.has(key(t))&&t.startedAt){
    calls.set(key(t),{id:key(t),role:t.agentId,name:experts[t.agentId],at:t.startedAt,status:t.status})
  }
  for(const c of calls.values()){
    const t=tasks.get(c.id)
    if(t?.status&&t.status!=='RUNNING'&&c.status==='RUNNING')c.status=t.status
    if(c.status==='RUNNING'&&run.status!=='RUNNING')c.status='UNKNOWN'
    c.end??=t?.completedAt
    const ms=Date.parse(c.end)-Date.parse(c.at)
    c.elapsed=Number.isFinite(ms)&&ms>=0?ms+' ms':''
    c.result=t?.summary?.trim()||(c.status==='RUNNING'?c.step:'')||c.detail||''
    if(c.status==='UNKNOWN')c.result='运行已结束，未收到该任务的终态'
    c.text=stateName(c.status)
  }
  if(run.status!=='RUNNING')phase=stateName(run.status)
  return {calls:[...calls.values()],phase}
}

export function liveEdges(run,trace){
  if(!run||run.invalidated)return []
  const paths=new Map()
  function put(from,to,status,label=''){
    const path=edge(from,to,{kind:status==='RUNNING'?'flowing':status==='COMPLETED'?'returned':'stopped',label})
    paths.set(path.key,path)
  }
  // Training traffic enters the training gateway, never the host-side gateway.
  put('nginx','assistant-gateway',run.status)
  if(run.supervisorStarted)put('assistant-gateway','SUP',run.status)
  for(const call of trace.calls){
    if(!call.from)continue
    if(call.via)put('SUP','assistant-runtime',call.status)
    put(call.from,call.role,call.status,'#'+call.no+' '+call.text)
  }
  return [...paths.values()]
}
