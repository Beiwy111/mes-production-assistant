<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { Database, RefreshCw, Search, ShieldCheck } from 'lucide-vue-next'
import request from '@/utils/request'
import { sampleRouting } from './replication.js'

const sample = ref(null)
const busy = ref(false)
const error = ref('')
const controller = new AbortController()
const total = computed(() => sample.value?.rows.length ?? 0)
const hits = computed(() => sample.value?.rows.filter(row => row.normal.route === 'replica').length ?? 0)
const syncText = computed(() => {
  if (sample.value.caughtUp) return '主从已追平'
  return { LAGGING: '复制落后', UNREACHABLE: '从库不可达' }[sample.value.state] || '同步状态未确认'
})
const summary = computed(() => {
  const other = total.value - hits.value
  if (!sample.value.caughtUp) return '采样时未确认从库已追平，请稍后重新检测。'
  if (other) return other + ' 次普通查询走了主库。刚登录或提交业务后可能优先读主库，等 5 秒再检测。'
  return '历史查询由从库分担，刚提交业务时优先从主库读取最新数据。'
})

async function refresh() {
  if (busy.value) return
  busy.value = true
  sample.value = null
  error.value = ''
  try {
    sample.value = await sampleRouting(request, controller.signal)
  } catch {
    if (!controller.signal.aborted) error.value = '未取得完整的读库结果，请检查管理员权限及主从服务后重新检测。'
  } finally {
    busy.value = false
  }
}
onMounted(refresh)
onUnmounted(() => controller.abort())
</script>

<template>
  <div class="replication">
    <section>
      <header>
        <div>
          <h3>读写分离演示</h3>
          <p>主库负责写入，从库分担历史查询。本次只读，不修改业务数据。</p>
        </div>
        <div class="actions">
          <template v-if="sample">
            <span class="sync" :class="{ warning: !sample.caughtUp }">{{ syncText }}</span>
            <time v-if="sample.time" title="GTID 检查时间">{{ new Date(sample.time).toLocaleTimeString('zh-CN', { hour12: false }) }}</time>
          </template>
          <el-button type="primary" :loading="busy" @click="refresh">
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
            <Search /><div><strong>普通查询</strong><small>系统自动选库</small></div>
          </div>
          <div class="source">
            <ShieldCheck /><div><strong>指定主库查询</strong><small>要求读取最新数据</small></div>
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
            <Database /><div><small>从库</small><strong>{{ hits ? 'MySQL ' + sample.replicas.join(' / ') : '本轮未命中' }}</strong></div>
          </div>
          <div class="target primary">
            <Database /><div><small>主库</small><strong>MySQL {{ sample.primary }}</strong></div>
          </div>
        </div>
        <footer aria-live="polite">
          <b :class="{ warning: hits < total || !sample.caughtUp }">普通查询命中从库 {{ hits }} / {{ total }} 次</b>
          <span>{{ summary }}</span>
        </footer>
      </template>
    </section>

    <section v-if="sample" class="results">
      <h3>同一业务，两次查询</h3>
      <div class="scroll">
        <table>
          <thead><tr><th>查询内容</th><th>普通查询</th><th>指定主库查询</th><th>条数对照</th></tr></thead>
          <tbody>
            <tr v-for="row in sample.rows" :key="row.kind">
              <th scope="row">{{ row.label }}</th>
              <td v-for="(read, index) in [row.normal, row.fresh]" :key="index">
                <b :class="read.route">{{ read.route === 'replica' ? '从库' : '主库' }} {{ read.id }}</b>
                {{ read.count }} 条 <small v-if="read.node">· {{ read.node }}</small>
              </td>
              <td :class="{ warning: row.normal.count !== row.fresh.count }">
                {{ row.normal.count === row.fresh.count ? '条数相同' : '条数不同' }}
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <p>数据库编号来自查询时的 <code>@@server_id</code>，mes-a、mes-b 是应用节点。每次最多返回 100 条，主从是否追平以 GTID 检查为准。</p>
    </section>
  </div>
</template>

<style scoped>
.replication { --green: #008572; }
section { background: #fff; border: 1px solid var(--line); border-radius: 12px; overflow: hidden; box-shadow: 0 2px 6px #20457008; }
header, .actions, .source, .target, footer { display: flex; align-items: center; gap: 12px; }
header, footer { flex-wrap: wrap; padding: 12px 20px; }
header { justify-content: space-between; }
h3, p { margin: 0; }
h3 { font-size: 17px; }
p, small, time { color: var(--muted); font-size: 13px; }
.actions :deep(svg) { margin-right: 6px; }
.sync, footer b { font-weight: 600; color: var(--green); }
.warning { color: #a1500d; }
.notice { padding: 42px 16px; text-align: center; }
.diagram {
  display: grid;
  grid-template-columns: 29% 42% 29%;
  grid-template-rows: repeat(2, 84px);
  align-items: center;
  background: radial-gradient(#dbe5f1 0.9px, transparent 1px) 0 0 / 18px 18px, #f8fbff;
  padding: 10px 8%;
  border-block: 1px solid var(--line);
}
.source, .target { padding: 9px 16px; background: white; border: 1px solid var(--line); border-radius: 10px; }
.source { grid-column: 1; }
.target { grid-column: 3; border-color: currentColor; }
.target.replica { grid-row: 1; }
.target.primary { grid-row: 2; }
.diagram strong { font-size: 17px; display: block; }
.diagram svg { flex-shrink: 0; }
.replica { color: var(--green); }
.primary { color: var(--blue); }
.idle { color: var(--muted); border: 1px dashed #b6c4d1; }
.links { position: relative; grid-area: 1 / 2 / 3 / 3; height: 100%; }
.links svg { width: 100%; height: 100%; fill: none; }
.links path { stroke: currentColor; stroke-width: 2.5; vector-effect: non-scaling-stroke; }
.links span {
  position: absolute; top: 25%; left: 50%; transform: translate(-50%, -50%);
  background: #fff; padding: 2px 12px; font-weight: 600; border-radius: 14px;
  border: 1px solid currentColor; white-space: nowrap;
}
.links span.primary { top: 75%; }
.links span.split { top: 50%; }
.results { padding: 14px 20px; margin-top: 14px; }
.scroll { overflow-x: auto; }
table { width: 100%; text-align: left; border-collapse: collapse; margin: 10px 0; white-space: nowrap; }
td, th { padding: 9px 14px; border-bottom: 1px solid #e7edf3; }
thead { background: #f6f9fc; color: #51657b; }
th { font-weight: 600; }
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
  .diagram { grid-template-rows: repeat(2, 72px); padding-block: 6px; }
  .source, .target { padding-block: 6px; }
  .results { margin-top: 12px; padding-block: 10px; }
  table { margin-block: 6px; }
  td, th { padding-block: 6px; }
}
@media (max-width: 760px) {
  header, footer, .results { padding: 10px; }
  .diagram { grid-template-columns: 39% 22% 39%; }
  .diagram strong { font-size: 14px; }
  .source svg, .target svg, td small { display: none; }
  .links span { font-size: 12px; padding: 1px 5px; }
  .actions { flex-wrap: wrap; gap: 6px; }
}
</style>
