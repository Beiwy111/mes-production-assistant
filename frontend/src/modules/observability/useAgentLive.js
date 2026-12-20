import {computed,ref,shallowRef,watch,onBeforeUnmount} from 'vue'
import request from '@/utils/request'
import {projectRun,liveEdges} from './liveAgentTrace'
import {experts} from './deploymentMap'

export function useAgentLive(enabled,group,core){
  const runs=shallowRef([]),pinned=ref(''),error=ref(false),at=ref(null)
  const run=computed(()=>runs.value.find(r=>r.runId===pinned.value)||runs.value[0])
  const trace=computed(()=>projectRun(run.value))
  const edges=computed(()=>liveEdges(run.value,trace.value))
  const diagram=computed(()=>{
    const current=run.value
    const info=trace.value
    return {...group.value,nodes:group.value.nodes.map(n=>{
      const gateway=n.id==='chat-gateway'
      if(gateway||n.id==='agent-runtime'){
        // The observable gateway belongs to the training stack. Host probes
        // on 18082/18083 belong to the separate historical deployment.
        const actual=core.value.find(c=>c.id===(gateway?'assistant-gateway':'assistant-runtime'))
        return {...actual,x:n.x,y:n.y,note:actual.status+' · '+(gateway?'28083':'28082')}
      }
      const sup=n.id==='SUP'
      const matches=info.calls.filter(c=>c.role===n.id)
      const last=matches.at(-1)
      const state=error.value?'连接中断':current?.invalidated?'证据已失效':!current?'等待提问':
        sup?info.phase:last?.text||(current.status==='RUNNING'?'尚无调用':'无调用记录')
      const rows=[['当前状态',state]]
      if(current)rows.push(['运行编号',current.runId])
      if(!current?.invalidated&&sup&&current?.reply)rows.push(['返回结果',current.reply])
      for(const c of matches)rows.push([(c.no?'#'+c.no+' ':'')+c.name,[c.text,c.elapsed,c.result].filter(Boolean).join(' · ')])
      return {...n,status:state,note:last?[last.no?'#'+last.no:'',state,last.elapsed].filter(Boolean).join(' · '):state,
        rows,role:sup?'总协调 · 实时任务':experts[n.id]+' · 实时任务'}
    })}
  })
  let timer,controller,channel,queued=false
  async function refresh(){
    clearTimeout(timer)
    if(!enabled.value)return
    if(controller){queued=true;return}
    const task=new AbortController()
    controller=task
    try{
      const data=await request.get('/assistant-workbench/runs/live',{signal:task.signal,silent:true,timeout:5000})
      if(task.signal.aborted)return
      if(!Array.isArray(data?.runs)||!data.at)throw new Error()
      runs.value=data.runs
      if(!data.runs.some(r=>r.runId===pinned.value))pinned.value=''
      at.value=data.at
      error.value=false
    }catch{
      if(task.signal.aborted)return
      error.value=true
      runs.value=[]
      at.value=null
    }finally{
      if(controller===task){
        controller=null
        const active=runs.value.some(r=>r.status==='RUNNING')
        timer=setTimeout(refresh,error.value?3000:queued?100:active?600:1800)
        queued=false
      }
    }
  }
  function clear(){
    clearTimeout(timer)
    controller?.abort()
    controller=null
    channel?.close()
    channel=null
    queued=false
    runs.value=[]
    pinned.value=''
    at.value=null
    error.value=false
    document.removeEventListener('visibilitychange',visible)
  }
  function visible(){if(!document.hidden)refresh()}
  watch(enabled,on=>{
    clear()
    if(!on)return
    refresh()
    document.addEventListener('visibilitychange',visible)
    if(typeof BroadcastChannel==='function'){
      channel=new BroadcastChannel('mes-workbench-progress')
      channel.onmessage=()=>refresh()
    }
  },{immediate:true})
  onBeforeUnmount(clear)
  return {run,runs,trace,edges,diagram,at,pinned,error,refresh}
}
