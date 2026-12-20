<script setup>
import {onMounted,onBeforeUnmount,ref} from 'vue'
import {useUserStore} from '@/stores/user'
import {measured,eventName,time,date} from './lab'
const user=useUserStore(),status=ref('连接中'),node=ref(''),lastPing=ref(''),count=ref(0),rows=ref([]),error=ref('')
const controller=new AbortController()
let ws, retry, active=true, timer, seq=0
const waiting=ref(false)
function replay(){
  if(ws?.readyState!==1||waiting.value)return
  error.value=''
  waiting.value=true
  ws.send(JSON.stringify({type:'replay'}))
  timer=setTimeout(()=>waiting.value=false,1600)
}
async function snapshot(e,source){
  const row={id:++seq,source,at:time(Date.now()),event:e?.eventType,eventId:e?.eventId,created:e?.created||e?.occurredAt}
  rows.value=[row,...rows.value].slice(0,12)
  try{
    const res=await measured('/mes/dashboard/command-center',{},controller.signal)
    const item=rows.value.find(r=>r.id===row.id)
    if(item)item.result={...res.data.summary,node:res.node,ms:res.ms}
  }catch{error.value='大屏快照回查失败'}
}
function connect(){
  clearTimeout(retry)
  status.value='连接中'
  const socket=new WebSocket(location.origin.replace(/^http/,'ws')+'/api/training/events')
  ws=socket
  socket.onopen=()=>socket.send(JSON.stringify({type:'authenticate',token:user.token}))
  socket.onmessage=({data})=>{
    const e=JSON.parse(data)
    if(e.type==='ready'){
      status.value='已认证';node.value=e.instanceId
      if(count.value++)snapshot(null,'重连补读')
      else replay()
    }else if(e.type==='ping'){
      lastPing.value=time(Date.now());socket.send(JSON.stringify({type:'pong'}))
    }else if(e.type==='business.changed')snapshot(e,'实时推送')
    else if(e.type==='history.replay'){
      if(e.rows?.length)snapshot(e.rows[0],'历史回放')
      else error.value='暂时没有可回放的生产事件'
    }
  }
  socket.onclose=()=>{
    clearTimeout(timer);waiting.value=false;status.value='已断开';node.value='';lastPing.value=''
    if(active)retry=setTimeout(connect,1800)
  }
}
onMounted(connect)
onBeforeUnmount(()=>{active=false;clearTimeout(retry);clearTimeout(timer);controller.abort();ws?.close()})
</script>
<template>
<div class="lab">
  <section>
    <header><h3>WebSocket 业务推送</h3><div class="actions">
      <el-button :disabled="!node" @click="ws.close()">断开并重连</el-button>
      <el-button type="primary" :disabled="!node||waiting" @click="replay">回放最近业务事件</el-button>
    </div></header>
    <div class="tiles route">
      <article><small>专用监测连接</small><strong>{{status}} {{node}}</strong></article>
      <article><small>最近心跳</small><strong>{{lastPing||'—'}}</strong></article>
      <article><small>事件通知</small><strong>{{eventName(rows[0]?.event)||rows[0]?.source||'等待推送'}}</strong></article>
      <article><small>运营大屏 · 快照回查</small><strong>{{rows[0]?.result?.ms??'—'}} ms</strong></article>
    </div>
    <div v-if="error" role="alert">{{error}}</div>
    <footer><span>重连 {{Math.max(0,count-1)}} 次 · 历史回放只发给当前连接</span><router-link target="_blank" to="/production/command-center">打开运营大屏 ↗</router-link></footer>
  </section>
  <section>
    <header><h3>事件与大屏回执</h3><small>当前订单快照</small></header>
    <div class="scroll"><table><thead><tr><th>接收</th><th>类型</th><th>业务事件</th><th>业务发生时间</th><th>回查节点</th><th>订单 / 城市</th><th>回查耗时</th></tr></thead>
    <tbody><tr v-for="(r,i) in rows" :key="i"><td>{{r.at}}</td><td><b>{{r.source}}</b></td><td :title="r.eventId">{{eventName(r.event)||'—'}}</td><td>{{date(r.created)}}</td><td>{{r.result?.node||'—'}}</td><td>{{r.result?.orderCount??'—'}} / {{r.result?.cityCount??'—'}}</td><td>{{r.result?.ms??'—'}} ms</td></tr></tbody></table></div>
    <footer v-if="rows[0]?.eventId">事件编号 {{rows[0].eventId}}</footer>
  </section>
</div>
</template>
