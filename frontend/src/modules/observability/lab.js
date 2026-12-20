import { ref, onMounted, onBeforeUnmount } from 'vue'
import request from '@/utils/request'

export const time = t => t ? new Date(Number(t)||t).toLocaleTimeString('zh-CN',{hour12:false}) : '—'
export const date = t => t ? new Date(Number(t)||t).toLocaleString('zh-CN',{hour12:false}) : '—'
export const eventName = t => ({
  'order.changed':'订单与发货变更','production.reported':'生产报工','production.dispatch.created':'生产派工','production.dispatch.reassigned':'重新派工',
  'production.plan.submitted':'计划提交','quality.inspection.passed':'质检通过','quality.inspection.submitted':'送检',
  'warehouse.inbound.confirmed':'确认入库','quality.inspection.changed':'质检变更'
})[t]||t
export const labPath='/training/operations/lab/'
export const getLab=(name,config)=>request.get(labPath+name,{silent:true,timeout:10000,...config})
export function useLab(load,interval=0){
  const busy=ref(false), error=ref(''), controller=new AbortController()
  const signal=controller.signal
  let timer
  async function refresh(){
    if(busy.value||signal.aborted)return
    busy.value=true
    error.value=''
    try{await load(signal)}
    catch(e){if(!signal.aborted)error.value=e.message||'暂时无法读取数据'}
    finally{busy.value=false}
  }
  onMounted(()=>{
    refresh()
    if(interval)timer=setInterval(()=>{if(!document.hidden)refresh()},interval)
  })
  onBeforeUnmount(()=>{controller.abort();clearInterval(timer)})
  return {busy,error,refresh,signal}
}
export function useHost(){
  const sample=ref({})
  const task=useLab(async signal=>{
    sample.value=await getLab('host',{signal})
    if(!sample.value.at || Date.now()-sample.value.at>45000)throw new Error('采样已中断，显示最后一次记录')
  },12000)
  return {sample,...task}
}
export async function measured(url,params,signal){
  const start=performance.now()
  let meta
  const data=await request.get(url,{params,signal,timeout:12000,silent:true,
    transformResponse:[...request.defaults.transformResponse,(body,headers)=>{
      meta={node:headers['x-mes-instance'],traceId:headers['x-trace-id']}
      return body
    }]})
  return {...meta,data,ms:Math.round(performance.now()-start)}
}
