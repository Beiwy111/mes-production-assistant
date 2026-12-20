<script setup>
import {ref,computed} from 'vue'
import {useLab,getLab,labPath,date,eventName} from './lab'
import request from '@/utils/request'
import {Database,Layers,FileDown} from 'lucide-vue-next'
const props=defineProps({mode:String})
const events=ref([]),received=ref({}),quality=ref([]),inspection=ref(null),chosen=ref(''),quantity=ref(20),result=ref(null),working=ref(false),issue=ref('')
const item=computed(()=>events.value.find(e=>e.eventId===chosen.value))
const logs=ref([])
const logError=ref('')
async function loadLogs(){
  logError.value=''
  try{
    const data=await request.get('/training/operations/logs',{signal,params:{limit:50},silent:true})
    logs.value=data.filter(r=>r.action==='http'&&r.traceId&&r.path&&!r.path.includes('internal')&&!r.path.includes('/operations/logs')).slice(0,5)
  }catch{logError.value='暂时无法读取请求日志'}
}
const labels={PENDING:'待发送',SENDING:'发送中',PUBLISHED:'已发布'}
const {busy,error,refresh,signal}=useLab(async signal=>{
  if(props.mode==='cache')return
  events.value=await getLab('events',{signal})
  if(!item.value)chosen.value=events.value[0]?.eventId
  if(props.mode==='queue'){
    const host=await getLab('host',{signal})
    received.value=host.received||{}
    if(!host.received||Date.now()-host.at>45000)throw new Error('通知服务接收记录未更新')
  }else{
    const r=await request.get('/training/history/quality',{silent:true,signal})
    quality.value=r.rows
    inspection.value=r.rows[0]?.inspection_id
    await loadLogs()
  }
},props.mode==='queue'?15000:0)
async function act(){
  working.value=true
  issue.value=''
  result.value=null
  try{
    if(props.mode==='cache'){
      result.value=await request.post(labPath+'cache-change',null,{signal,params:{quantity:quantity.value},silent:true})
    }else{
      const file=await request.get('/training/quality/export',{params:{inspectionId:inspection.value},signal,responseType:'blob',silent:true})
      if(!file.type.includes('spreadsheetml'))throw new Error('无法生成质检表格')
      const a=document.createElement('a')
      a.href=URL.createObjectURL(file)
      a.download='inspection-'+inspection.value+'.xlsx'
      a.click()
      setTimeout(()=>URL.revokeObjectURL(a.href),5000)
      result.value=(file.size/1024).toFixed(1)+' KB'
    }
  }catch(e){issue.value=e.message||'操作失败'}finally{working.value=false}
}
</script>
<template>
<div class="lab" style="margin-top:16px">
  <section v-if="mode==='cache'">
    <header><div><h3>修改后缓存失效</h3><small>工单计划量副本 · 自动回滚</small></div>
      <div class="actions"><label>新数量 <input type="number" min="1" max="9999" v-model.number="quantity" :disabled="working" style="width:90px"/></label>
        <el-button type="primary" :loading="working" :disabled="!Number.isInteger(quantity)||quantity<1||quantity>9999" @click="act">修改并复查</el-button></div>
    </header>
    <div class="tiles route"><article v-for="(label,i) in ['首次读取','再次读取','修改并删键后读取','回填后复查']" :key="label">
      <component :is="result?.reads[i].hit?Layers:Database"/><small>{{label}}</small>
      <strong>{{result?(result.reads[i].hit?'命中缓存':'读取 MySQL'):'待执行'}}</strong>
      <b v-if="result">{{result.reads[i].quantity}} 台</b>
    </article></div>
    <footer v-if="result"><span>{{result.order}} · 生产参考版本 {{result.revision}}</span>
      <b>{{result.reads[3].quantity===result.quantity?'新值核对一致':'缓存值不一致'}}</b></footer>
  </section>
  <template v-else>
    <section v-if="mode==='components'">
      <header><h3>Apache POI · 质检报告</h3><div class="actions">
        <select v-model="inspection" aria-label="质检单" :disabled="working" @change="result=null">
          <option v-for="r in quality" :key="r.inspection_id" :value="r.inspection_id">{{r.inspection_no}} · {{r.batch_no}}</option>
        </select>
        <el-button type="primary" :disabled="!inspection" :loading="working" @click="act"><FileDown/>导出 Excel</el-button>
      </div></header>
      <div class="strip"><div class="rail"><span>检验摘要</span><span>检测项</span><span>版本历史</span></div><b>{{result||quality.length+' 张可选质检单'}}</b></div>
    </section>
    <section>
      <header><h3>{{mode==='queue'?'业务消息生命周期':'Jackson · 业务事件解析'}}</h3>
        <div class="actions">
          <select v-model="chosen" aria-label="业务事件"><option v-for="e in events" :key="e.eventId" :value="e.eventId">{{eventName(e.eventType)}} · {{e.aggregateId}} · {{e.eventId.slice(0,8)}}</option></select>
          <el-button :loading="busy" @click="refresh">刷新</el-button>
        </div>
      </header>
      <div v-if="!item" class="empty">{{busy?'读取中…':'暂无业务事件'}}</div>
      <template v-else>
        <div v-if="mode==='queue'" class="tiles route">
          <article><small>发件箱 · {{item.aggregateId}}</small><strong>{{eventName(item.eventType)}}</strong><small>{{date(item.created)}}</small></article>
          <article><small>RabbitMQ · 重试 {{item.attempts}} 次</small><strong>{{labels[item.status]||item.status}}</strong><small>{{date(item.published)}}</small></article>
          <article><small>通知服务 · 按事件编号匹配</small><strong>{{received[item.eventId]?'已接收':'未匹配到回执'}}</strong><small>{{date(received[item.eventId])}}</small></article>
        </div>
        <pre v-else>{{item.envelope||'事件格式异常'}}</pre>
        <footer><code>{{item.eventId}}</code><router-link :to="{path:'/system/operations',query:{tab:'logs',eventId:item.eventId}}">关联日志 →</router-link></footer>
      </template>
    </section>
    <section v-if="mode==='components'">
      <header><h3>Log4j2 · 最近请求</h3><div class="actions"><el-button @click="loadLogs">刷新日志</el-button><router-link to="/system/distributed?tab=trace">追踪业务请求 →</router-link></div></header>
      <div v-if="!logs.length||logError" class="empty">{{logError||'等待日志采集'}}</div>
      <div v-else class="scroll"><table><thead><tr><th>时间</th><th>节点</th><th>接口</th><th>状态</th><th>请求编号</th></tr></thead>
        <tbody><tr v-for="r in logs" :key="r.id"><td>{{date(r.at)}}</td><td>{{r.node}}</td><td>{{r.method}} {{r.path}}</td><td>{{r.http}}</td>
          <td><router-link :to="{path:'/system/operations',query:{tab:'logs',traceId:r.traceId}}"><code>{{r.traceId}}</code></router-link></td></tr></tbody>
      </table></div>
    </section>
  </template>
  <section v-if="error||issue"><div role="alert">{{issue||error}}</div></section>
</div>
</template>
