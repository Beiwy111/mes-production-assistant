<template>
  <main class="operations">
    <header><div><small>最近采样 {{ fmt(latest?.at) }}</small></div>
      <div class="controls"><el-select v-model="node" aria-label="采样节点" style="width:155px" @change="refresh"><el-option v-for="n in nodes" :key="n" :value="n" :label="n" /></el-select>
      <el-select v-model="hours" aria-label="历史时段" style="width:130px" @change="refresh"><el-option v-for="h in [1,6,24,168]" :key="h" :value="h" :label="`最近 ${h} 小时`" /></el-select>
      <el-button @click="refresh">刷新</el-button></div>
    </header>
    <el-alert v-if="error || stale" :type="error?'error':'warning'" :title="error || '采样已中断，以下是最近一次记录'" :closable="false" />
    <div class="cards">
      <article><small>MySQL 从库</small><strong>{{ label(latest?.replica) }}</strong></article>
      <article><small>Neo4j 同步</small><strong>{{ label(latest?.graph) }}</strong></article>
      <article><small>待消费 / 延迟重试</small><strong>{{ latest?.ready ?? '—' }} / {{ latest?.retry ?? '—' }}</strong></article>
      <article><small>当前节点请求 P95</small><strong>{{ p95 == null ? '—' : Math.round(p95) + ' ms' }}</strong></article>
    </div>
    <OperationsTrend v-if="!faultOnly" :points="points" />
    <section class="panel">
      <div class="line"><h3>故障与恢复</h3><el-select v-model="status" aria-label="告警状态" style="width:130px" @change="latestPage"><el-option label="全部记录" value="ALL" /><el-option label="活动告警" value="ACTIVE" /><el-option label="已恢复" value="RESOLVED" /></el-select></div>
      <el-table :data="alerts" size="small" empty-text="此范围内没有告警">
        <el-table-column label="故障" min-width="155"><template #default="{row}">{{ kind(row.kind) }} · #{{ row.id }}</template></el-table-column>
        <el-table-column label="状态" min-width="140"><template #default="{row}"><el-tag :type="row.closedAt?'success':'warning'">{{ row.closedAt?'已恢复':label(row.phase) }}</el-tag></template></el-table-column>
        <el-table-column label="首次发现 / 恢复时间" min-width="170"><template #default="{row}">{{ fmt(row.openedAt) }}<div v-if="row.closedAt">{{ fmt(row.closedAt) }}</div></template></el-table-column>
        <el-table-column prop="node" label="观测节点" min-width="110" />
        <el-table-column width="90"><template #default="{row}"><el-button link type="primary" @click="details(row.id)">时间线</el-button></template></el-table-column>
      </el-table>
      <el-button v-if="earlier" text @click="older">更早告警</el-button>
      <el-button v-if="before" text @click="latestPage">回到最新</el-button>
    </section>
    <section ref="logSection" class="panel"><OperationsLogs ref="logView" /></section>
    <el-drawer v-model="drawer" title="告警时间线" size="min(520px, 94%)" append-to-body>
      <el-alert v-if="detailError" type="error" :title="detailError" :closable="false"/>
      <template v-if="detail"><h3>{{ kind(detail.row.kind) }} · #{{ detail.row.id }}</h3>
        <el-timeline><el-timeline-item v-for="e in detail.timeline" :key="e.id" :timestamp="fmt(e.at)">
          <b>{{ action(e.action) }} · {{ label(e.phase) }}</b><div>{{ e.node }}</div>
          <div v-if="e.facts.ready!=null">待消费 {{ e.facts.ready }}，延迟重试 {{ e.facts.retry }}</div>
          <div v-if="e.facts.dbServerId">流水实际读取数据库 {{ e.facts.dbServerId }}</div>
          <el-button v-if="e.traceId" link type="primary" @click="findLogs({traceId:e.traceId})">查看请求日志</el-button>
          <el-button v-if="e.eventId" link type="primary" @click="findLogs({eventId:e.eventId})">查看事件日志</el-button>
        </el-timeline-item></el-timeline>
        <el-button v-if="detail.nextBefore" text @click="olderTimeline">加载更早的记录</el-button>
      </template>
    </el-drawer>
  </main>
</template>

<script setup>
import {computed,nextTick,onMounted,onUnmounted,ref} from 'vue'
import request from '@/utils/request'
import OperationsTrend from './OperationsTrend.vue'
import OperationsLogs from './OperationsLogs.vue'
defineProps({faultOnly:Boolean})
const states={HEALTHY:'正常',LAGGING:'复制落后',UNREACHABLE:'从库不可达',SOURCE_UNKNOWN:'主库读数未知',GTID_UNKNOWN:'GTID 未知',PROBE_ERROR:'探测失败',UNKNOWN:'读数未知',DISABLED:'未启用',DOWN:'图谱不可读',DOWN_BACKLOG:'图谱不可读，消息积压',CATCHING_UP:'图谱正在追平',BACKLOG:'图谱消息积压',INVALID:'存在异常消息'}
const label=s=>states[s] || '等待读数'
const kind=k=>k==='MYSQL_REPLICA'?'MySQL 复制':'Neo4j 图谱同步'
const action=a=>({OPEN:'产生告警',CHANGE:'故障变化',EVIDENCE:'业务日志',RECOVER:'自动解除'})[a] || a
const fmt=t=>t?new Date(t).toLocaleString('zh-CN',{hour12:false}):'—'
const node=ref(''),hours=ref(1),status=ref('ALL'),history=ref({}),live=ref(null),alerts=ref([]),error=ref(''),earlier=ref(false)
const drawer=ref(false),detail=ref(null),detailError=ref(''),logView=ref(null),logSection=ref(null),selected=ref(null)
const nodes=computed(()=>(history.value.latest || []).map(s=>s.node))
const latest=computed(()=>(history.value.latest || []).find(s=>s.node===node.value))
const p95=computed(()=>live.value?.instanceId===node.value ? live.value.requests?.p95Ms : latest.value?.p95)
const points=computed(()=>(history.value.points || []).filter(p=>p.node===node.value))
const stale=computed(()=>latest.value && (!latest.value.available || history.value.asOf-latest.value.at>Math.max(30000,history.value.intervalSeconds*3500)))
const before=ref(null),olderEvents=ref([])
let timer,seq=0,detailSeq=0,active=true
async function refresh() {
  clearTimeout(timer); const id=++seq
  try {
    const [h,a,l]=await Promise.all([
      request.get('/training/operations/history',{params:{hours:hours.value,...(node.value?{node:node.value}:{})},silent:true}),
      request.get('/training/operations/alerts',{params:{status:status.value,limit:50,...(before.value?{before:before.value}:{})},silent:true}),
      request.get('/training/operations',{silent:true}).catch(()=>null)
    ])
    if(id!==seq || !active)return
    history.value=h; live.value=l;alerts.value=a;earlier.value=a.length===50;error.value=''
    if(!nodes.value.includes(node.value))node.value=nodes.value.includes(l?.instanceId)?l.instanceId:(nodes.value[0] || '')
    if(drawer.value && selected.value) await details(selected.value,true)
  } catch(e) {if(id===seq && active)error.value=e.message || '运行监控暂不可用'}
  finally { if(active && id===seq) timer=setTimeout(refresh,5000) }
}
function older(){before.value=alerts.value.at(-1)?.id;refresh()}
function latestPage(){before.value=null;refresh()}
function allEvents(a,b){return [...new Map([...a,...b].map(e=>[e.id,e])).values()].sort((x,y)=>x.at-y.at || x.id-y.id)}
async function details(id,quiet=false){
  selected.value=id;const n=++detailSeq
  if(!quiet){detail.value=null;olderEvents.value=[];drawer.value=true}
  try{
    const d=await request.get('/training/operations/alerts/'+id,{silent:true})
    if(n===detailSeq){
      if(olderEvents.value.length && detail.value){d.timeline=allEvents(olderEvents.value,d.timeline);d.nextBefore=detail.value.nextBefore}
      detail.value=d;detailError.value=''
    }
  }
  catch(e){if(n===detailSeq) detailError.value=e.message || '时间线读取失败'}
}
async function olderTimeline(){
  const current=detail.value
  if(!current?.nextBefore)return
  const n=++detailSeq
  try{
    const more=await request.get('/training/operations/alerts/'+current.row.id,{params:{before:current.nextBefore},silent:true})
    if(n!==detailSeq)return
    olderEvents.value=allEvents(current.timeline,more.timeline)
    detail.value={...current,timeline:olderEvents.value,nextBefore:more.nextBefore}
  }catch(e){if(n===detailSeq) detailError.value=e.message || '时间线读取失败'}
}
async function findLogs(filter){drawer.value=false;await nextTick();await logView.value?.open(filter);logSection.value?.scrollIntoView({block:'start'})}
onMounted(()=>{refresh();logView.value?.open({})})
onUnmounted(()=>{active=false;seq++;detailSeq++;clearTimeout(timer)})
</script>
<style scoped>
.operations{display:grid;gap:14px;padding:16px;color:var(--el-text-color-primary)}
header,.line,.controls{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap}
h2,h3{margin:0}.line{margin-bottom:10px}.operations small{color:var(--el-text-color-secondary)}
.cards{display:grid;gap:12px;grid-template-columns:repeat(auto-fit,minmax(150px,1fr))}
article,.panel{background:var(--el-bg-color);border:1px solid var(--el-border-color-light);border-radius:8px;padding:14px;min-width:0}
article{display:grid;gap:6px}strong{font-size:18px}.el-timeline{padding:20px}
</style>
