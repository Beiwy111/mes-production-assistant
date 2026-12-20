<script setup>
import { computed, ref, onMounted, onUnmounted } from 'vue'
import { FileCheck2, Inbox, MailOpen, MessagesSquare, RefreshCw, Search } from 'lucide-vue-next'
import request from '@/utils/request'

defineProps({ mode: { type: String, required: true } })
const draft = ref('')
const planNo = ref('')
const pinned = ref('')
const events = ref([])
const available = ref(false)
const error = ref(false)
const loading = ref(false)
const refreshed = ref('')
const current = computed(() => pinned.value ? events.value.find(row => row.eventId === pinned.value) : events.value[0])
const time = value => value ? new Date(value).toLocaleTimeString('zh-CN', { hour12: false }) : ''
const date = value => new Date(value).toLocaleDateString('zh-CN')
const steps = computed(() => {
  const r = current.value
  if (!r) return []
  const pending = { PENDING: r.retries ? '等待重试' : '待发送', SENDING: '发送中' }
  return [
    [FileCheck2, '计划员提交', r.createdAt, ''],
    [MessagesSquare, 'RabbitMQ 确认', r.publishedAt, pending[r.status] || '无确认记录'],
    [Inbox, '主管收件箱', r.receivedAt, available.value ? '待送达' : '暂无法核对'],
    [MailOpen, '主管首次打开', r.openedAt, available.value ? '无打开记录' : '暂无法核对']
  ]
})

let controller, timer
async function refresh() {
  clearTimeout(timer)
  controller?.abort()
  const { signal } = controller = new AbortController()
  loading.value = true
  try {
    const result = await request.get('/training/operations/plan-deliveries', {
      signal, params: { planNo: planNo.value }, silent: true
    })
    if (signal.aborted) return
    events.value = result.events
    available.value = result.receiptsAvailable
    error.value = false
    refreshed.value = time(Date.now())
  } catch {
    if (!signal.aborted) error.value = true
  } finally {
    if (!signal.aborted) {
      loading.value = false
      timer = setTimeout(() => { if (!document.hidden) refresh() }, 4000)
    }
  }
}
function search(value) {
  draft.value = planNo.value = value.trim()
  pinned.value = ''
  events.value = []
  refresh()
}
function resume() { if (!document.hidden) refresh() }
onMounted(() => {
  refresh()
  document.addEventListener('visibilitychange', resume)
})
onUnmounted(() => {
  clearTimeout(timer)
  controller?.abort()
  document.removeEventListener('visibilitychange', resume)
})
</script>

<template>
  <section class="delivery" aria-label="生产计划通知追踪">
    <div class="toolbar">
      <h3>生产计划 · 派工通知</h3>
      <form @submit.prevent="search(draft)">
        <el-input v-model="draft" clearable maxlength="50" placeholder="按计划编号查询" aria-label="计划编号" @clear="search('')" />
        <el-button native-type="submit"><Search :size="15" />查询</el-button>
      </form>
      <el-select v-model="pinned" aria-label="提交记录" :empty-values="[null, undefined]"
        :placeholder="planNo ? '该计划最新提交' : '跟随最新提交'">
        <el-option value="" :label="planNo ? '该计划最新提交' : '跟随最新提交'" />
        <el-option v-for="row in events" :key="row.eventId" :value="row.eventId"
          :label="[row.planNo, date(row.createdAt), time(row.createdAt)].join('  ')" />
      </el-select>
      <el-button :disabled="loading" @click="refresh"><RefreshCw :size="14" />刷新</el-button>
    </div>
    <div v-if="error" class="warn" role="alert">更新失败{{ refreshed ? '，上次更新 ' + refreshed : '' }}</div>
    <div v-else-if="events.length && !available" class="warn">通知服务暂不可用，收件和打开状态待核对</div>
    <template v-if="current">
      <div class="identity">
        <strong>{{ current.planNo }}</strong>
        <span>{{ date(current.createdAt) }}</span>
        <span v-if="current.openedAt" class="ok">主管已打开</span>
        <span v-else-if="current.receivedAt" class="ok">已送达主管收件箱</span>
        <span v-else>{{ available ? '投递中' : '收件状态未知' }}</span>
        <span class="updated">更新于 {{ refreshed }}</span>
      </div>
      <ol>
        <li v-for="[icon, label, stamp, fallback] in steps" :key="label" :class="{ done: stamp }">
          <component :is="icon" :size="19" />
          <div>{{ label }}<small>{{ stamp && date(stamp) !== date(current.createdAt) ? date(stamp) : '' }} {{ time(stamp) || fallback }}</small></div>
        </li>
      </ol>
      <div class="detail" v-if="mode === 'trace'">
        <span v-if="current.request">接口 <code>{{ current.request }}</code></span>
        <span v-if="current.instance">处理节点 <code>{{ current.instance }}</code></span>
        <span>请求编号 <code>{{ current.traceId }}</code></span>
        <router-link :to="{ path: '/system/operations', query: { tab: 'logs', traceId: current.traceId } }">查看请求日志 ↗</router-link>
      </div>
      <div class="detail" v-else>
        <span>交换机 <code>mes.training.events</code></span>
        <span>队列 <code>mes.training.notifications</code></span>
        <span>发布状态 <code>{{ current.status }}</code></span>
        <span>发布重试 <code>{{ current.retries }} 次</code></span>
      </div>
      <div class="detail">
        <span>事件编号 <code>{{ current.eventId }}</code></span>
        <span v-if="current.notificationId">通知编号 <code>{{ current.notificationId }}</code></span>
        <span v-if="mode === 'queue'">路由键 <code>production.plan.submitted</code></span>
      </div>
    </template>
    <div v-else-if="!error" class="empty">{{ loading ? '查询中…' : pinned ? '该提交已不在最近 30 条内，请按计划编号查询' : '未找到计划提交记录' }}</div>
  </section>
</template>

<style scoped>
.delivery { font-size: 13px; color: var(--muted); font-variant-numeric: tabular-nums; padding-bottom: 16px; }
.toolbar, .identity, .detail, form { display: flex; align-items: center; flex-wrap: wrap; gap: 9px; }
.toolbar { padding: 14px 20px; border-bottom: 1px solid var(--line); }
h3 { margin: 0 auto 0 0; }
form { flex-wrap: nowrap; }
.el-input { width: 178px; }
.el-select { width: 255px; }
.toolbar .lucide { margin-right: 5px; }
.identity { margin: 16px 20px; gap: 14px; }
strong { font-size: 16px; color: var(--ink); }
.updated { margin-left: auto; font-size: 12px; }
.ok { color: #087965; }
ol { display: grid; grid-template-columns: repeat(4, 1fr); list-style: none; padding: 17px; margin: 0 20px 13px; background: #f7f9fe; border-radius: 6px; }
li { display: flex; align-items: center; gap: 10px; font-size: 14px; }
li:not(:last-child)::after { content: ''; flex: 1; margin: 0 16px; border-top: 1px dashed #bfcee5; }
li.done { color: var(--ink); }
.done .lucide, a { color: var(--blue); }
small { display: block; color: var(--muted); font-size: 13px; margin-top: 4px; }
.detail { gap: 3px 24px; padding: 3px 20px; line-height: 1.6; overflow-wrap: anywhere; }
code { color: var(--ink); margin-left: 5px; font: 13px/1.6 Consolas, 'Courier New', monospace; }
.warn, .empty { padding: 16px 20px 0; }
.warn { color: #975000; }
@media(max-width: 1000px) {
  ol { grid-template-columns: 1fr 1fr; gap: 16px; }
  li:not(:last-child)::after { display: none; }
  h3 { width: 100%; }
}
@media(max-width: 560px) { ol { grid-template-columns: 1fr; } }
</style>
