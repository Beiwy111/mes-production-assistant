<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ArrowRight, Database, Monitor, Search, Server, Waypoints, FileCheck2 } from 'lucide-vue-next'
import request from '@/utils/request'
import { logFilter, matchTrace, reports, traceHistory, waterfall } from './diagnostics'

const kind = ref('inventory')
const receipt = ref(null)
const input = ref('')
const rows = ref([])
const busy = ref(false)
const error = ref('')
const logNote = ref('')
const searching = ref(false)
const host = window.location.host
const actions = { event: '图谱已消费', retry: '图谱重试', invalid: '异常消息', reconcile: '来源对账' }
const steps = computed(() => {
  const r = receipt.value
  return [
    [Monitor, '浏览器', reports[r.kind], 'GET'],
    [Waypoints, '统一入口', r.gateway || '未标识', host],
    [Server, '应用节点', r.node || '未标识', ''],
    [Database, '实际读库', r.route + ' ' + r.db, 'MySQL'],
    [FileCheck2, '返回结果', r.count + ' 条', '往返 ' + r.ms + ' ms']
  ]
})
let controller, timer
function cancel() {
  clearTimeout(timer)
  controller?.abort()
  searching.value = false
}

async function logs(params, signal, current = null, retries = 0) {
  searching.value = true
  try {
    const data = await request.get('/training/operations/logs', {
      params: { ...params, limit: 50 }, silent: true, signal, timeout: 6500
    })
    if (signal.aborted) return
    if (!Array.isArray(data)) throw new Error()
    rows.value = data
    const found = matchTrace(current, data)
    if (found) logNote.value = '已核对同一请求 · 服务端耗时 ' + found.detail
    else if (current && !data.length && retries > 0) {
      logNote.value = '等待日志采集…'
      timer = setTimeout(() => logs(params, signal, current, retries - 1), 3000)
    } else if (!data.length) logNote.value = '暂无关联记录'
    else if (current) logNote.value = '已查到关联记录，但未能完整核对节点、库号及返回码。'
    else logNote.value = '查到 ' + data.length + ' 条关联记录'
  } catch {
    if (!signal.aborted) logNote.value = '暂时无法读取日志，请检查管理员权限和采集服务。'
  } finally {
    if (!signal.aborted) searching.value = false
  }
}

async function trace() {
  if (busy.value) return
  cancel()
  controller = new AbortController()
  const { signal } = controller
  busy.value = true
  input.value = error.value = logNote.value = ''
  receipt.value = null
  rows.value = []
  try {
    const result = await traceHistory(request, kind.value, signal)
    if (signal.aborted) return
    receipt.value = result
    input.value = result.traceId || ''
    const filter = logFilter(input.value)
    if (filter?.traceId) logs(filter, signal, result, 5)
    else logNote.value = '未取得有效的请求编号，无法关联日志。'
  } catch {
    if (!signal.aborted) error.value = '未取得完整的查询回执，请检查服务后重试。'
  } finally {
    if (!signal.aborted) busy.value = false
  }
}

function search() {
  cancel()
  rows.value = []
  const filter = logFilter(input.value)
  if (!filter) { logNote.value = '请输入 32 位请求编号或完整事件编号。'; return }
  controller = new AbortController()
  const same = receipt.value && filter.traceId === receipt.value.traceId
  logs(filter, controller.signal, same ? receipt.value : null)
}

onMounted(trace)
onUnmounted(cancel)
</script>

<template>
  <div class="diagnostics">
    <section>
      <header>
        <h3>请求路径</h3>
        <div class="tools">
          <el-select v-model="kind" :disabled="busy" aria-label="追踪业务" style="width:130px">
            <el-option v-for="(label, key) in reports" :key="key" :label="label" :value="key" />
          </el-select>
          <el-button type="primary" :loading="busy" @click="trace"><Search v-if="!busy" />发起追踪</el-button>
        </div>
      </header>
      <div v-if="receipt" class="flow measured">
        <template v-for="([icon, label, value, note],i) in steps" :key="label">
          <ArrowRight v-if="i" class="arrow" />
          <article>
            <component :is="icon" /><small>{{ label }}</small>
            <strong>{{ value }}</strong><small class="step-detail">{{ note }}</small>
          </article>
        </template>
      </div>
      <div v-else class="notice" role="status">{{ error || '正在查询…' }}</div>
      <footer v-if="receipt">
        <span>请求编号 <code>{{ receipt.traceId || '未提供' }}</code></span>
        <b>HTTP {{ receipt.http }} · 业务码 {{ receipt.code }}</b>
      </footer>
    </section>
    <div v-if="waterfall(receipt).length" class="lab">
      <section>
        <header><h3>请求耗时瀑布图</h3><small>服务端计时 · 其余含网络和浏览器</small></header>
        <div v-for="row in waterfall(receipt)" :key="row.name" class="compare">
          <span>{{row.name}}</span><div class="track"><i :style="{marginLeft:row.left+'%',width:row.width+'%'}"></i></div>
          <b>{{row.ms}} ms</b>
        </div>
      </section>
    </div>
    <section>
      <header>
        <h3>关联日志</h3>
        <form class="tools" @submit.prevent="search">
          <el-input v-model="input" placeholder="输入 traceId 或 eventId" aria-label="查询请求编号或事件编号"
            :disabled="busy" clearable @input="cancel(); rows = []; logNote = ''" />
          <el-button native-type="submit" :loading="searching" :disabled="busy">查询日志</el-button>
        </form>
      </header>
      <p class="note" role="status">{{ logNote }}</p>
      <div v-if="rows.length" class="scroll">
        <table>
          <thead><tr><th>时间</th><th>节点</th><th>记录</th><th>库号</th><th>HTTP / 业务码</th><th>耗时或详情</th></tr></thead>
          <tbody>
            <tr v-for="row in rows" :key="row.id">
              <td>{{ new Date(row.at).toLocaleString('zh-CN', { hour12: false }) }}</td>
              <td>{{ row.node }}</td>
              <td>{{ row.method || actions[row.action] || row.action }} {{ row.path }}
                <small v-if="row.traceId && row.traceId !== input.trim().toLowerCase()">请求 {{ row.traceId }}</small>
                <small v-if="row.eventId">事件 {{ row.eventId }}</small>
              </td>
              <td>{{ row.dbServerId ?? '—' }}</td>
              <td>{{ row.http ?? '—' }} / {{ row.code ?? '—' }}</td>
              <td>{{ row.detail || '—' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </div>
</template>
