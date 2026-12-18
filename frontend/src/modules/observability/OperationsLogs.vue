<template>
  <section class="logs">
    <h3>日志查询</h3>
    <form @submit.prevent="search()">
      <el-input v-model.trim="form.node" aria-label="日志节点" placeholder="节点" clearable />
      <el-input v-model.trim="form.traceId" aria-label="traceId" placeholder="traceId" clearable />
      <el-input v-model.trim="form.eventId" aria-label="eventId" placeholder="eventId" clearable />
      <el-button native-type="submit" type="primary">查询日志</el-button>
    </form>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-table :data="rows" size="small" empty-text="没有匹配的日志">
      <el-table-column label="时间" width="165"><template #default="{row}">{{ time(row.at) }}</template></el-table-column>
      <el-table-column prop="node" label="节点" min-width="110"/>
      <el-table-column label="记录" min-width="225"><template #default="{row}">{{ row.method || actions[row.action] || row.action }} {{ row.path || row.detail }}<span v-if="row.code"> · {{ row.code }}</span><span v-if="row.dbServerId"> · 数据库 {{ row.dbServerId }}</span></template></el-table-column>
      <el-table-column label="关联标识" min-width="285"><template #default="{row}"><div v-if="row.traceId">traceId {{ row.traceId }}</div><div v-if="row.eventId">eventId {{ row.eventId }}</div></template></el-table-column>
    </el-table>
    <el-button v-if="more" text @click="search(true)">更早日志</el-button>
  </section>
</template>

<script setup>
import { reactive, ref } from 'vue'
import request from '@/utils/request'
const form=reactive({node:'',traceId:'',eventId:''}), rows=ref([]), error=ref(''), more=ref(false)
const actions={event:'图谱已消费',retry:'图谱重试',reconcile:'来源对账',reconcile_retry:'对账重试',invalid:'异常消息',broker_retry:'消息连接重试'}
let version=0, applied={}
const time = ms => new Date(ms).toLocaleString('zh-CN',{hour12:false})
async function search(append=false) {
  const seq=++version
  if (!append) { applied=Object.fromEntries(Object.entries(form).filter(([,v])=>v)); rows.value=[]; more.value=false }
  error.value=''
  try {
    const params={...applied,limit:50}
    if (append && rows.value.length) params.before=rows.value.at(-1).id
    const data=await request.get('/training/operations/logs',{params,silent:true})
    if (seq!==version) return
    rows.value=append ? [...rows.value,...data] : data
    more.value=data.length===50
  } catch(e){ if(seq===version) error.value=e.message || '日志读取失败' }
}
function open(filter) { Object.assign(form,{node:'',traceId:'',eventId:''},filter); return search() }
defineExpose({open})
</script>
<style scoped>
form {display:grid;grid-template-columns:minmax(95px,1fr) minmax(125px,2fr) minmax(125px,2fr) auto;gap:8px;margin-bottom:10px}
h3 {margin:0 0 12px;font-size:16px}.logs {min-width:0}
@media(max-width:700px){form{grid-template-columns:1fr 1fr}}
</style>
