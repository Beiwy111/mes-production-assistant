<script setup>
import {computed,defineAsyncComponent,ref} from 'vue'
import request from '@/utils/request'
import {useLab,date} from './lab'
const Canvas=defineAsyncComponent(()=>import('@/components/assistant/knowledge/Neo4jGraphCanvas.vue'))
const samples=ref([]),order=ref(null),selected=ref(null),data=ref(null),metrics=ref({})
const names={ Order:'订单', OrderItem:'订单行', Plan:'生产计划', WorkOrder:'生产工单', Dispatch:'派工', Report:'报工', Inspection:'质检', InspectionRound:'检验轮次', Receipt:'成品入库' }
const graph=computed(()=>({
  nodes:data.value.nodes.map(n=>({id:n.id,labels:[n.kind],properties:{...n.properties,name:(names[n.kind]||n.kind)+' #'+n.source_id}})),
  edges:data.value.edges.map(e=>({...e,properties:{reliability:e.reliability}}))
}))
const source=computed(()=>[...data.value.nodes,...data.value.edges].find(n=>n.id===selected.value?.id))
const {error,busy,refresh}=useLab(async signal=>{
  const opts={signal,silent:true,timeout:12000}
  const [list,ops]=await Promise.all([request.get('/training/graph/samples',opts),request.get('/training/operations',opts)])
  samples.value=[...new Map(list.map(r=>[r.orderId,r])).values()]
  metrics.value=ops.graph||{}
  if(!samples.value.length)throw new Error('未配置可追溯订单')
  if(!samples.value.some(r=>r.orderId===order.value))order.value=samples.value[0].orderId
  const next=await request.get('/training/graph/'+order.value,opts)
  if(next.generation!==data.value?.generation || !data.value){data.value=next;selected.value=null}
},15000)
</script>
<template>
<div class="lab">
  <section>
    <header><h3>订单关系同步</h3><div class="actions">
      <select aria-label="授权订单" v-model="order" :disabled="busy" @change="data=null;refresh()"><option v-for="r in samples" :key="r.orderId" :value="r.orderId">{{r.orderNo}}</option></select>
      <el-button type="primary" :loading="busy" @click="refresh">核对来源</el-button>
    </div></header>
    <div class="tiles route">
      <article><small>MySQL · 已核对订单</small><strong>{{metrics.checkedOrders??'—'}} 笔</strong></article>
      <article><small>RabbitMQ · 待消费 / 重试</small><strong>{{metrics.queues?.ready??'—'}} / {{metrics.queues?.retry??'—'}}</strong></article>
      <article><small>同步服务 · 来源不一致</small><strong>{{metrics.unmatched??'—'}} 笔</strong></article>
      <article><small>Neo4j · {{metrics.state||'—'}}</small><strong>{{data?.nodeCount??'—'}} 节点 / {{data?.edgeCount??'—'}} 关系</strong></article>
    </div>
    <div v-if="error" role="alert">{{error}}</div>
    <footer v-else-if="data"><b>{{data.syncMode==='AUTOMATIC'?'自动同步':'维护发布'}} · SQL 来源已核对</b><span>发布于 {{date(data.publishedAt)}} · 缺失关联 {{data.missingLinks.length}}</span></footer>
  </section>
  <section v-if="data">
    <header><h3>订单到入库</h3><code>{{source?source.source_table+' #'+source.source_id:'来源指纹 '+data.sourceHash.slice(0,18)}}</code></header>
    <div style="height:410px;position:relative"><Canvas :graph="graph" :selected="selected" :visible="true" :relation-labels="true" :view-key="data.generation" @select="selected=$event"/></div>
  </section>
</div>
</template>
