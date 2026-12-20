<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { Database, RefreshCw, Search, ShieldCheck } from 'lucide-vue-next'
import request from '@/utils/request'
import { sampleRouting } from './replication.js'
import ReplicationDemo from './ReplicationDemo.vue'

const sample = ref(null)
const busy = ref(false)
const error = ref('')
const controller = new AbortController()
let retryTimer
const retryPending = ref(false)
const total = computed(() => sample.value?.rows.length ?? 0)
const hits = computed(() => sample.value?.rows.filter(row => row.normal.route === 'replica').length ?? 0)
const syncText = computed(() => {
  if (sample.value.caughtUp) return '主从已追平'
  return { LAGGING: '复制落后', UNREACHABLE: '从库不可达' }[sample.value.state] || '同步状态未确认'
})
const summary = computed(() => {
  const other = total.value - hits.value
  if (retryPending.value) return '5 秒后自动复测'
  if (!sample.value.caughtUp) return '从库未确认追平'
  return other ? '普通查询命中主库 ' + other + ' 次' : ''
})

async function refresh(allowRetry = false) {
  if (busy.value) return
  clearTimeout(retryTimer)
  retryPending.value = false
  busy.value = true
  sample.value = null
  error.value = ''
  try {
    sample.value = await sampleRouting(request, controller.signal)
    if (allowRetry && !controller.signal.aborted && sample.value.consistent &&
        sample.value.caughtUp && hits.value < total.value) {
      retryPending.value = true
      retryTimer = setTimeout(() => refresh(), 5000)
    }
  } catch {
    if (!controller.signal.aborted) error.value = '未取得完整的读库结果，请检查管理员权限及主从服务后重新检测。'
  } finally {
    busy.value = false
  }
}
onMounted(() => refresh(true))
onUnmounted(() => { clearTimeout(retryTimer); controller.abort() })
</script>

<template>
  <div class="replication">
    <ReplicationDemo />
    <section>
      <header>
        <h3>查询路由</h3>
        <div class="actions">
          <template v-if="sample">
            <span class="sync" :class="{ warning: !sample.caughtUp }">{{ syncText }}</span>
            <time v-if="sample.time" title="GTID 检查时间">{{ new Date(sample.time).toLocaleTimeString('zh-CN', { hour12: false }) }}</time>
          </template>
          <el-button :loading="busy" @click="refresh()">
            <RefreshCw v-if="!busy" :size="15" />{{ busy ? '检测中' : '重新检测' }}
          </el-button>
        </div>
      </header>
      <p v-if="busy" class="notice" role="status">正在对照普通查询和指定主库查询…</p>
      <p v-else-if="error" class="notice warning" role="alert">{{ error }}</p>
      <p v-else-if="sample && !sample.consistent" class="notice warning" role="alert">
        实际库号与路由不一致，本轮暂不统计分流结果。请核对下方记录和数据源配置。
      </p>
      <template v-else-if="sample">
        <div class="diagram">
          <div class="source">
            <Search /><div><strong>普通查询</strong></div>
          </div>
          <div class="source">
            <ShieldCheck /><div><strong>指定主库查询</strong></div>
          </div>
          <div class="links" aria-hidden="true">
            <svg viewBox="0 0 300 160" preserveAspectRatio="none">
              <path v-if="hits" class="replica" d="M0 40 H298 M288 34 L298 40 L288 46" />
              <path v-if="hits < total" class="primary" d="M0 40 C128 40 153 120 296 120" />
              <path class="primary" d="M0 120 H298 M288 114 L298 120 L288 126" />
            </svg>
            <span v-if="hits" class="replica">{{ hits }} 次</span>
            <span v-if="hits < total" class="primary split">{{ total - hits }} 次</span>
            <span class="primary">{{ total }} 次</span>
          </div>
          <div class="target replica" :class="{ idle: !hits }">
            <Database /><div>从库 <strong>{{ hits ? 'MySQL ' + sample.replicas.join(' / ') : '本轮未命中' }}</strong></div>
          </div>
          <div class="target primary">
            <Database /><div>主库 <strong>MySQL {{ sample.primary }}</strong></div>
          </div>
        </div>
        <footer aria-live="polite">
          <b :class="{ warning: hits < total || !sample.caughtUp }">从库命中 {{ hits }} / {{ total }}</b>
          <span v-if="summary">{{ summary }}</span>
        </footer>
      </template>
    </section>

    <section v-if="sample" class="results">
      <h3>业务查询对照</h3>
      <div class="scroll">
        <table>
          <thead><tr><th>查询内容</th><th>普通查询</th><th>指定主库查询</th><th>返回条数</th></tr></thead>
          <tbody>
            <tr v-for="row in sample.rows" :key="row.kind">
              <th scope="row">{{ row.label }}</th>
              <td v-for="(read, index) in [row.normal, row.fresh]" :key="index">
                <b :class="read.route">{{ read.route === 'replica' ? '从库' : '主库' }} {{ read.id }}</b>
                {{ read.count }} 条 <small v-if="read.node">· {{ read.node }}</small>
              </td>
              <td :class="{ warning: row.normal.count !== row.fresh.count }">
                {{ row.normal.count === row.fresh.count ? '一致' : '不一致' }}
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </div>
</template>

<style scoped>
header, .actions, .source, .target, footer { display: flex; align-items: center; gap: 12px; }
header, footer { flex-wrap: wrap; padding: 14px 20px; }
.actions, footer { font-size: 13px; color: var(--muted); }
header { justify-content: space-between; }
h3, p { margin: 0; }
p, small, time { color: var(--muted); font-size: 13px; }
.actions :deep(svg) { margin-right: 6px; }
.sync, footer b { font-weight: 500; color: var(--green); }
.warning { color: #a1500d; }
.notice { padding: 42px 16px; text-align: center; }
.diagram {
  display: grid;
  grid-template-columns: 28% 44% 28%;
  grid-template-rows: repeat(2, 56px);
  align-items: center;
  padding: 10px 7%;
  background: var(--surface);
  border-block: 1px solid var(--line);
}
.source, .target { padding: 9px 16px; background: white; border: 1px solid var(--line); border-radius: 6px; }
.source { grid-column: 1; }
.target { grid-column: 3; }
.target strong { margin-left: 6px; }
.source svg, .target svg { width: 17px; height: 17px; }
.target.replica { grid-row: 1; }
.target.primary { grid-row: 2; }
.diagram strong { font-size: 14px; }
.diagram svg { flex-shrink: 0; }
.replica { color: var(--green); }
.primary { color: var(--blue); }
.idle { color: var(--muted); border: 1px dashed #b6c4d1; }
.links { position: relative; grid-area: 1 / 2 / 3 / 3; height: 100%; }
.links svg { width: 100%; height: 100%; fill: none; }
.links path { stroke: currentColor; stroke-width: 1.25; vector-effect: non-scaling-stroke; }
.links span {
  position: absolute; top: 25%; left: 50%; transform: translate(-50%, -50%);
  background: var(--surface); padding: 0 12px; font-size: 13px; white-space: nowrap;
}
.links span.primary { top: 75%; }
.links span.split { top: 50%; }
.results { padding: 14px 20px; margin-top: 16px; }
.scroll { overflow-x: auto; }
table { width: 100%; text-align: left; border-collapse: collapse; margin: 12px 0 0; font-size: 13px; white-space: nowrap; }
td, th { padding: 9px 14px; border-bottom: 1px solid #e7edf3; }
thead { background: #f6f9fc; color: #51657b; }
tbody tr:last-child > * { border-bottom: 0; }
td b { border-radius: 5px; background: #edf4ff; padding: 3px 8px; margin-right: 8px; }
td b.replica { background: #e6f7f1; }
@media (prefers-reduced-motion: no-preference) {
  .links path { animation: draw .55s ease-out; }
  @keyframes draw { from { stroke-dasharray: 0 500; } to { stroke-dasharray: 500 500; } }
}
@media (max-width: 1050px) {
  .diagram { padding-inline: 3%; grid-template-columns: 33% 34% 33%; }
  .source, .target { padding-inline: 10px; }
  td, th { padding-inline: 8px; }
}
@media (max-height: 800px) and (min-width: 761px) {
  header, footer { padding-block: 8px; }
  .diagram { grid-template-rows: repeat(2, 50px); padding-block: 6px; }
  .source, .target { padding-block: 6px; }
  .results { margin-top: 12px; padding-block: 10px; }
  table { margin-block: 6px; }
  td, th { padding-block: 6px; }
}
@media (max-width: 760px) {
  header, footer, .results { padding: 10px; }
  .diagram { grid-template-columns: 39% 22% 39%; }
  .diagram strong { display: block; font-size: 13px; margin: 0; }
  .source svg, .target svg, td small { display: none; }
  .links span { font-size: 12px; padding: 1px 5px; }
  .actions { flex-wrap: wrap; gap: 6px; }
}
</style>
