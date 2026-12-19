<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ArrowRight, Database, Inbox, Layers, MailCheck, Play, RefreshCw, Send } from 'lucide-vue-next'
import request from '@/utils/request'
import { hitRate, outboxCount } from './diagnostics'

const props = defineProps({ service: { type: String, required: true } })
const queue = props.service === 'queue'
const controller = new AbortController()
const snapshot = ref(null)
const sampledAt = ref('')
const result = ref(null)
const reading = ref(false)
const probing = ref(false)
const issue = ref('')
const loadError = ref('')
const metrics = computed(() => {
  if (!snapshot.value) return []
  const { broker, outbox, graph, cache } = snapshot.value
  if (queue) return [
    ['待发送', outboxCount(outbox, 'PENDING')], ['发送中', outboxCount(outbox, 'SENDING')],
    ['已发布', outboxCount(outbox, 'PUBLISHED')], ['通知待消费', broker?.notificationReady],
    ['通知死信', broker?.deadLetters], ['图谱待消费', graph?.queues?.ready]
  ]
  return [
    ['业务命中率', hitRate(cache)], ['命中', cache?.hits], ['未命中', cache?.misses],
    ['加载原始数据', cache?.contentLoads], ['缓存异常回退', cache?.fallbacks]
  ]
})
const stages = computed(() => {
  const r = result.value
  if (queue) return [
    [Send, '发送前', r ? r.before + ' 条' : '临时队列'],
    [Inbox, 'RabbitMQ 入队', r ? r.queued + ' 条' : '等待发送'],
    [MailCheck, '取出并确认后', r ? r.remaining + ' 条' : '等待消费']
  ]
  return ['first','second'].map((key, i) => {
    const value = r?.[key]
    return [value?.hit ? Layers : Database, i ? '第二次查询' : '第一次查询',
      value ? (value.hit ? '命中 Memcached' : '未命中，读取 MySQL') : '工艺路线数量', value && '工艺路线 ' + value.routes + ' 条']
  })
})
const conclusion = computed(() => {
  if (probing.value) return queue ? '正在发送、取出并核对消息…' : '正在连续读取两次工艺路线数量…'
  const r = result.value
  if (!r) return queue ? '发送一条只含随机编号的消息，观察队列中待消费数量的变化。' : '对同一临时键连续查询两次，观察第二次是否需要访问数据库。'
  if (queue) return '收发编号一致，已确认消费。消息编号 ' + r.messageId
  const reads = [r.first, r.second].filter(item => !item.hit).length
  return '本轮查询 2 次，读取 MySQL ' + reads + ' 次，命中缓存 ' + (2 - reads) + ' 次。'
})

async function refresh() {
  if (reading.value) return
  reading.value = true
  loadError.value = ''
  try {
    const data = await request.get('/training/operations', { signal: controller.signal, silent: true, timeout: 10000 })
    if (!data?.instanceId) throw new Error()
    snapshot.value = data
    sampledAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
  } catch {
    snapshot.value = null
    loadError.value = '无法读取业务指标，请检查管理员权限和监控服务。'
  } finally {
    reading.value = false
  }
}

async function probe() {
  if (probing.value || reading.value || !snapshot.value) return
  probing.value = true
  issue.value = ''
  result.value = null
  try {
    const data = await request.post('/training/operations/' + props.service + '-probe', null, {
      silent: true, signal: controller.signal, timeout: 10000
    })
    const valid = queue ? data?.messageId && [data.before, data.queued, data.remaining].every(Number.isInteger)
      : [data?.first, data?.second].every(r => typeof r?.hit === 'boolean' && Number.isInteger(r.routes))
    if (!valid) throw new Error()
    result.value = data
  } catch {
    issue.value = queue ? '未能核对消息收发，请检查 RabbitMQ 后重试。' : '未能核对两次查询，请检查缓存和数据库后重试。'
  } finally {
    probing.value = false
    if (!controller.signal.aborted) refresh()
  }
}

onMounted(refresh)
onUnmounted(() => controller.abort())
</script>

<template>
  <div class="diagnostics">
    <section>
      <header>
        <div>
          <h3>{{ queue ? '消息队列演示' : '缓存命中演示' }}</h3>
          <p>{{ queue ? '消息只进入临时队列，测试结束后删除队列，不发送业务通知。' : '连续查询工艺路线数量。演示缓存独立存放，用完即清理。' }}</p>
        </div>
        <el-button type="primary" :loading="probing" :disabled="reading || !snapshot" @click="probe">
          <Play v-if="!probing" />{{ queue ? '发送一条测试消息' : '连续查询两次' }}
        </el-button>
      </header>
      <div class="flow" :class="{ measured: result }">
        <template v-for="([icon, label, value, note], i) in stages" :key="label">
          <ArrowRight v-if="i" class="arrow" />
          <article :class="{ pending: !result }">
            <component :is="icon" /><small>{{ label }}</small>
            <strong>{{ value }}</strong><small v-if="note">{{ note }}</small>
          </article>
        </template>
      </div>
      <footer aria-live="polite" :class="{ warning: issue }">{{ issue || conclusion }}</footer>
    </section>
    <section>
      <header>
        <h3>{{ queue ? '业务消息 · RabbitMQ' : '业务缓存 · Memcached' }}</h3>
        <div class="tools">
          <span v-if="snapshot">{{ snapshot.instanceId }} · {{ sampledAt }}</span>
          <el-button :loading="reading" :disabled="probing" @click="refresh"><RefreshCw v-if="!reading" />刷新指标</el-button>
        </div>
      </header>
      <p v-if="loadError" class="warning note" role="alert">{{ loadError }}</p>
      <template v-else-if="snapshot">
        <div class="metrics">
          <div v-for="[name,value] in metrics" :key="name">
            <small>{{ name }}</small><strong>{{ value ?? '—' }}</strong>
          </div>
        </div>
        <p v-if="queue" class="note">
          <b :class="{ warning: !snapshot.broker?.reachable }">{{ snapshot.broker?.reachable ? '消息服务可达' : snapshot.broker?.enabled === false ? '消息服务未启用' : '未确认消息服务可达' }}</b>
          · 前三项来自业务发件箱，已发布仅表示已交给消息服务。图谱重试 {{ snapshot.graph?.queues?.retry ?? '—' }} 条，异常 {{ snapshot.graph?.queues?.invalid ?? '—' }} 条。
        </p>
        <p v-else class="note">仅统计 {{ snapshot.instanceId }} 启动以来的业务缓存访问。刷新时可能切换节点。上方临时键演示不计入业务指标。</p>
      </template>
    </section>
  </div>
</template>
