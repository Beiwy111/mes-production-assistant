<template>
  <div class="charts">
    <section><h3>MySQL 从库状态</h3><div class="plot"><BoardChart :option="replicaOption" /></div></section>
    <section><h3>图谱同步</h3><div class="plot"><BoardChart :option="graphOption" /></div></section>
    <section><div class="title"><h3>节点运行</h3><el-select v-model="metric" aria-label="趋势指标" size="small" style="width:140px"><el-option v-for="(name,key) in metrics" :key="key" :value="key" :label="name"/></el-select></div>
      <div class="plot"><BoardChart :option="runtimeOption"/></div></section>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import BoardChart from '@/components/board/BoardChart.vue'
const props = defineProps({ points: { type: Array, required: true } })
const states = ['追平', '落后', '不可达']
const metrics={p95:'请求 P95（ms）',heapMiB:'JVM 堆（MiB）',outboxPending:'待发送业务事件'}
const metric=ref('p95')
function make(series, yAxis) {
  return {
    animation: false, tooltip: { trigger: 'axis' }, legend: { bottom: 0 },
    grid: { left: 53, right: Array.isArray(yAxis)?52:20, top: 18, bottom: 56 },
    xAxis: { type: 'time' }, yAxis, series: series.map(([name, field, step, axis=0]) => ({
      type: 'line', name, step, yAxisIndex:axis, showSymbol: props.points.length < 3, connectNulls: false,
      data: props.points.map(p => [p.at, p[field] ?? null])
    }))
  }
}
const replicaOption = computed(() => make([['复制状态', 'replicaLevel', 'end']], {
  type: 'value', min: 0, max: 2, interval: 1, axisLabel: { formatter: n => states[n] }
}))
const graphOption = computed(() => make([['待消费及重试', 'backlog'], ['待追平订单', 'unmatched'],['图谱状态','graphLevel','end',1]], [
  { type: 'value', min: 0, minInterval: 1 }, { type:'value',min:0,max:2,interval:1,splitLine:{show:false},axisLabel:{formatter:n=>['正常','待处理','不可读'][n]} }
]))
const runtimeOption=computed(()=>make([[metrics[metric.value],metric.value]],{type:'value',min:0}))
</script>
<style scoped>
.charts { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(310px,100%),1fr)); gap:14px }
section { border:1px solid var(--el-border-color-light); border-radius:8px; padding:14px; background:var(--el-bg-color) }
h3 { font-size:15px; margin:0 0 7px }.plot { height:190px }
.title{display:flex;justify-content:space-between;align-items:center;gap:8px}
</style>
