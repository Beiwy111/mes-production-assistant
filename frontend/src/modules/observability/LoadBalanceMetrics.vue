<script setup>
import { computed, defineAsyncComponent, ref } from 'vue'
import { RefreshCw } from 'lucide-vue-next'
import { nodeColor } from './loadBalance'

const BoardChart = defineAsyncComponent(() => import('@/components/board/BoardChart.vue'))
const props = defineProps({
  snapshot: { type: Object, required: true },
  loading: Boolean,
  disabled: Boolean
})
defineEmits(['refresh'])

const metric = ref('heapMiB')
const metrics = { heapMiB: '堆内存', p95: 'P95 耗时' }
const unit = computed(() => metric.value === 'heapMiB' ? 'MiB' : 'ms')
const time = computed(() => props.snapshot.asOf
  ? new Date(props.snapshot.asOf).toLocaleTimeString('zh-CN', { hour12: false }) : '')
const number = value => value == null ? '—' : value.toLocaleString('zh-CN')
const share = row => props.snapshot.total ? row.requests * 100 / props.snapshot.total : null
const hasData = computed(() => props.snapshot.points.some(p => p[metric.value] != null))
const options = computed(() => {
  const { nodes, points, asOf } = props.snapshot
  const axisLabel = { fontSize: 11, color: '#667795', hideOverlap: true }
  const field = metric.value
  const suffix = unit.value
  return {
    animation: false,
    grid: { top: 16, bottom: 26, left: 42, right: 22 },
    tooltip: {
      trigger: 'axis', confine: true, renderMode: 'richText',
      valueFormatter: n => n == null ? '—' : n.toFixed(1) + ' ' + suffix
    },
    xAxis: {
      type: 'time', min: asOf - 3600000, max: asOf, splitNumber: 5,
      axisLabel: { ...axisLabel, formatter: '{HH}:{mm}' },
      axisLine: { lineStyle: { color: '#dfe6f0' } }, axisTick: { show: false }
    },
    yAxis: {
      type: 'value', splitNumber: 3, scale: true, min: ({ min }) => Math.max(0, Math.floor(min * .94)),
      axisLabel, splitLine: { lineStyle: { type: 'dashed', color: '#e4eaf4' } }
    },
    series: nodes.map(({ name }, index) => {
      const color = nodeColor(index)
      const data = points.filter(p => p.name === name).map(p => [p.at, p[field]])
      return {
        name, data, type: 'line', showSymbol: data.length === 1, connectNulls: false,
        itemStyle: { color }, lineStyle: { width: 1.6, color },
        areaStyle: { color: { type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
          colorStops: [{ offset: 0, color: color + '35' }, { offset: 1, color: color + '02' }] } }
      }
    })
  }
})
</script>

<template>
  <div class="balance-metrics">
    <section>
      <header>
        <h3>节点趋势 <small>近 1 小时 · {{ unit }}</small></h3>
        <div class="switch" role="group" aria-label="趋势指标">
          <button v-for="(text, key) in metrics" :key="key" type="button"
            :aria-pressed="metric === key" @click="metric = key">{{ text }}</button>
        </div>
      </header>
      <div class="legend">
        <span v-for="(row, i) in snapshot.nodes" :key="row.name" :style="{ '--tone': nodeColor(i) }">{{ row.name }}</span>
      </div>
      <div v-if="hasData" class="plot" role="img" :aria-label="'近一小时节点' + metrics[metric] + '趋势，单位 ' + unit">
        <BoardChart :option="options" />
      </div>
      <div v-else class="plot missing">暂无采样</div>
    </section>
    <section>
      <header>
        <h3>节点累计请求</h3>
        <div class="sample">
          <time>采样 {{ time }}</time>
          <button type="button" :disabled="disabled" aria-label="刷新节点指标" title="刷新节点指标" @click="$emit('refresh')">
            <RefreshCw :size="15" :class="{ spinning: loading }" />
          </button>
        </div>
      </header>
      <div class="distribution" aria-hidden="true">
        <template v-if="snapshot.total">
          <i v-for="(row, i) in snapshot.nodes" :key="row.name"
            :style="{ width: share(row) + '%', background: nodeColor(i) }" />
        </template>
      </div>
      <div class="scroll">
        <table>
          <thead><tr><th>节点</th><th>请求数</th><th>占比</th><th>错误</th><th>P95 (ms)</th></tr></thead>
          <tbody>
            <tr v-for="(row, i) in snapshot.nodes" :key="row.name">
              <td><span :style="{ '--tone': nodeColor(i) }">{{ row.name }}</span></td>
              <td>{{ number(row.requests) }}</td>
              <td>{{ share(row) == null ? '—' : share(row).toFixed(1) + '%' }}</td>
              <td>{{ number(row.errors) }}</td>
              <td>{{ row.p95?.toFixed(1) ?? '—' }}</td>
            </tr>
            <tr v-if="!snapshot.nodes.length"><td colspan="5">暂无节点</td></tr>
          </tbody>
        </table>
      </div>
    </section>
  </div>
</template>

<style scoped>
.balance-metrics { display:grid; grid-template-columns:1.35fr 1fr; gap:16px; margin-top:16px; }
section { min-width:0; padding:16px 20px 12px; }
header, .switch, .sample, .legend, .distribution { display:flex; align-items:center; gap:8px; }
header { flex-wrap:wrap; justify-content:space-between; min-height:30px; }
h3 { margin:0; }
small, time, .legend { color:var(--muted); font-size:12px; font-weight:400; }
small { margin-left:8px; white-space:nowrap; }
.switch { background:#f1f4fa; border-radius:6px; padding:3px; gap:2px; }
button { font:inherit; font-size:12px; cursor:pointer; color:var(--muted); border:0; border-radius:4px; background:transparent; padding:4px 10px; }
button:hover { color:var(--blue); }
button:disabled { cursor:default; opacity:.5; }
button[aria-pressed="true"] { color:var(--blue); background:white; box-shadow:0 1px 3px #3048761a; }
.sample button { display:grid; padding:6px; border:1px solid var(--line); }
.legend { gap:18px; margin-top:8px; flex-wrap:wrap; }
span::before { content:""; width:8px; height:8px; border-radius:50%; display:inline-block; margin-right:7px; background:var(--tone); }
.plot { height:clamp(150px, 17vh, 215px); }
.missing { display:grid; place-items:center; color:var(--muted); }
.distribution { margin:23px 0 18px; border-radius:3px; overflow:hidden; height:8px; gap:0; background:var(--surface); }
.distribution i { height:100%; }
.distribution i + i { box-shadow:-2px 0 0 #fff; }
.scroll { overflow-x:auto; }
table { width:100%; border-collapse:collapse; font-size:13px; white-space:nowrap; text-align:right; }
th, td { padding:11px 6px; text-align:inherit; }
th { color:var(--muted); font-size:12px; }
td { border-top:1px solid var(--line); }
tr > :first-child { text-align:left; padding-left:0; }
tr > :last-child { padding-right:0; }
@media (max-width:1150px) { .balance-metrics { grid-template-columns:1fr 1fr; } section { padding-inline:12px; } }
@media (max-width:1000px) { .balance-metrics { grid-template-columns:minmax(0,1fr); } }
@media (max-height:820px) { .balance-metrics { margin-top:12px; } section { padding-block:12px 8px; } }
@media (prefers-reduced-motion:no-preference) {
  .spinning { animation:spin .8s infinite linear; }
  @keyframes spin { to { transform:rotate(360deg); } }
}
</style>
