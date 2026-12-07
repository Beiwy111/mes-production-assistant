<script setup>
import { computed, defineAsyncComponent, onMounted, onUnmounted, ref } from 'vue'
import request from '@/utils/request'
const Canvas = defineAsyncComponent(() => import('@/components/assistant/knowledge/Neo4jGraphCanvas.vue'))
const visible = defineModel({ type: Boolean })
const samples = ref([]), order = ref(''), data = ref(null), error = ref(''), loading = ref(false), selected = ref(null)
const names = { Order: '订单', OrderItem: '订单行', Plan: '生产计划', WorkOrder: '生产工单', Dispatch: '派工', Report: '报工', Inspection: '质检', InspectionRound: '检验轮次', Receipt: '成品入库' }
const automatic = ref(import.meta.env.VITE_TRAINING_GRAPH_AUTO_SYNC === 'true')
const options = computed(() => {
  const groups = new Map()
  for (const row of samples.value) {
    if (!groups.has(row.orderId)) groups.set(row.orderId, { orderId: row.orderId, orderNo: row.orderNo, work: [] })
    groups.get(row.orderId).work.push(row.workOrderNo)
  }
  return [...groups.values()]
})
let sequence = 0, timer
const graph = computed(() => ({ nodes: (data.value?.nodes || []).map(n => ({ id: n.id, labels: [n.kind], properties: { ...n.properties, name: `${names[n.kind] || n.kind} #${n.source_id}`, source_table: n.source_table, source_id: n.source_id } })), edges: (data.value?.edges || []).map(e => ({ ...e, properties: { source_table: e.source_table, source_id: e.source_id, reliability: e.reliability } })) }))
const selectedRecord = computed(() => (selected.value?.kind === 'node' ? graph.value.nodes : graph.value.edges).find(row => row.id === selected.value?.id))
async function load(quiet = false) {
  clearTimeout(timer)
  if (!order.value || !visible.value) return
  const id = ++sequence
  if (!quiet) { loading.value = true; error.value = ''; data.value = null; selected.value = null }
  try {
    const next = await request.get(`/training/graph/${order.value}`, { silent: true })
    if (id !== sequence) return
    automatic.value = next.syncMode === 'AUTOMATIC'
    if (data.value?.generation !== next.generation) { data.value = next; selected.value = null }
    error.value = ''
  } catch (e) {
    if (id !== sequence) return
    data.value = null; selected.value = null
    error.value = e.message || '关系追溯暂不可用，请稍后重试'
  } finally {
    if (id === sequence) {
      loading.value = false
      if (automatic.value && visible.value) timer = setTimeout(() => load(true), 5000)
    }
  }
}
onUnmounted(() => { sequence++; clearTimeout(timer) })
onMounted(async () => {
  try { samples.value = await request.get('/training/graph/samples', { silent: true }); order.value = String(samples.value[0]?.orderId || ''); await load() }
  catch (e) { error.value = e.message || '读取追溯样本失败' }
})
</script>
<template>
  <el-dialog v-model="visible" title="生产关系追溯" width="92%" top="3vh" destroy-on-close class="training-business-graph">
    <div class="graph-toolbar">
      <el-select v-model="order" aria-label="追溯样本" style="width: 420px" @change="load()">
        <el-option v-for="s in options" :key="s.orderId" :label="`${s.work.join('、')} / ${s.orderNo}`" :value="String(s.orderId)" />
      </el-select>
      <el-button :loading="loading" @click="load()">重新核对</el-button>
      <span v-if="data" data-testid="graph-verification">SQL 来源已核对 · {{ data.nodeCount }} 个节点 / {{ data.edgeCount }} 条关系</span>
    </div>
    <el-alert v-if="error" :title="error" type="warning" :closable="false" />
    <template v-if="data">
      <p class="graph-caption">{{ automatic ? '业务提交后自动同步' : '维护发布' }} · 最近发布时间 {{ data.publishedAt }}</p>
      <div style="height: 64vh; position: relative">
        <Canvas :graph="graph" :selected="selected" :visible="visible" :relation-labels="true" :view-key="data.generation" @select="selected = $event" />
      </div>
      <div v-if="selectedRecord" data-testid="graph-provenance">来源：{{ selectedRecord.properties?.source_table }} #{{ selectedRecord.properties?.source_id }} · {{ selectedRecord.properties?.name || selectedRecord.id }}</div>
      <details><summary>来源核对明细与缺失关联（{{ data.missingLinks.length }}）</summary>
        <ul><li v-for="node in graph.nodes" :key="node.id"><el-button link @click="selected = { kind: 'node', id: node.id }">查看来源：{{ node.properties.name }}</el-button> · {{ node.properties.source_table }} #{{ node.properties.source_id }}</li></ul>
        <pre>{{ { generation: data.generation, sourceHash: data.sourceHash, missingLinks: data.missingLinks } }}</pre>
      </details>
    </template>
  </el-dialog>
</template>
<style scoped>
.graph-toolbar { display: flex; align-items: center; gap: 12px; margin-bottom: 12px; }
.graph-caption { color: #64748b; font-size: 13px; }
pre { white-space: pre-wrap; max-height: 160px; overflow: auto; }
</style>
