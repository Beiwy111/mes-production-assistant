<script setup>
import { computed, onUnmounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Database, GitBranch, Layers, MessagesSquare, Monitor, Network, Play, RotateCcw, Send, Server, Square, Waypoints } from 'lucide-vue-next'
import request from '@/utils/request'
import { batchSize, useLoadBalance } from './loadBalance'
import ReplicationPanel from './ReplicationPanel.vue'
import TracePanel from './TracePanel.vue'
import ServicePanel from './ServicePanel.vue'
import './diagnostics.css'

const route = useRoute()
const router = useRouter()
const tabs = [
  ['balance', '负载均衡', Network], ['replication', '读写分离', Database],
  ['trace', '请求全链路追踪', GitBranch], ['queue', '消息队列', MessagesSquare], ['cache', '缓存', Layers]
]
const tab = computed(() => tabs.find(([key]) => key === route.query.tab)?.[0] ?? 'balance')
const { loading, error, loadNodes, gateway, records, nodes, running, start, stop } = useLoadBalance(request)
const host = window.location.host
const last = computed(() => records.value.at(-1))
const colors = ['#2463ce', '#008572', '#8557c6', '#b66915']
const activeIndex = computed(() => nodes.value.findIndex(n => n.name === last.value?.node))
const color = index => colors[index % colors.length] || '#bd4a30'
const slots = computed(() => Array.from({ length: batchSize }, (_, i) => records.value[i]))
const routePath = index => {
  const y = (index + 0.5) * 100 / nodes.value.length
  return 'M0 50 H16 C50 50 50 ' + y + ' 84 ' + y + ' H100'
}
const message = computed(() => {
  if (!last.value) return '点击连续发送，观察同一个入口的请求分别由哪些节点处理。'
  if (last.value.issue === '未标识') return '响应没有 X-MES-Instance，无法判断处理节点。'
  if (last.value.issue) return '本次请求' + last.value.issue + '，未计入节点分布。'
  if (running.value || records.value.length === 1) return '第 ' + records.value.length + ' 次请求由 ' + last.value.node + ' 响应，浏览器往返 ' + last.value.ms + ' ms。'
  const hits = nodes.value.filter(n => n.count)
  return '本轮有 ' + hits.length + ' 个节点响应。' + hits.map(n => n.name + ' 处理 ' + n.count + ' 次').join('，') + '。'
})

watch(tab, current => {
  if (current === 'balance') loadNodes()
  else stop()
}, { immediate: true })
onUnmounted(stop)
</script>

<template>
  <div class="distributed">
    <div class="monitor-content">
      <header class="heading">
        <h2>分布式运行监控</h2>
        <router-link to="/dashboard/admin"><ArrowLeft :size="16" />返回工作台</router-link>
      </header>
      <nav aria-label="监控模块">
        <button v-for="[key, name, icon] in tabs" :key="key" type="button" :aria-pressed="tab === key"
          @click="router.replace({ query: key === 'balance' ? {} : { tab: key } })">
          <component :is="icon" :size="17" />{{ name }}
        </button>
      </nav>

      <ReplicationPanel v-if="tab === 'replication'" />
      <TracePanel v-else-if="tab === 'trace'" />
      <ServicePanel v-else-if="tab === 'queue' || tab === 'cache'" :key="tab" :service="tab" />
      <section v-else class="balance-panel">
        <header class="controls">
          <div>
            <h3>请求分流演示</h3>
            <code>GET /api/training/health</code>
          </div>
          <div class="buttons">
            <el-button :disabled="running || !records.length" @click="records = []"><RotateCcw />重置</el-button>
            <el-button :disabled="running || loading || !!error" @click="start(1)"><Send />发送一次</el-button>
            <el-button v-if="running" type="danger" plain @click="stop"><Square />停止发送</el-button>
            <el-button v-else type="primary" :disabled="loading || !!error" @click="start(batchSize)">
              <Play />连续发送 {{ batchSize }} 次
            </el-button>
          </div>
        </header>

        <div v-if="error" class="notice" role="alert">
          {{ error }} <el-button size="small" @click="loadNodes">重试</el-button>
        </div>
        <div v-else class="traffic">
          <div class="station">
            <div class="device"><Monitor :size="26" /></div>
            <strong>浏览器</strong>
            <small>{{ running ? '正在发送' : records.length ? '已完成 ' + records.length + ' 次' : '等待发送' }}</small>
          </div>
          <div class="wire" aria-hidden="true"><i v-if="running" :key="records.length"></i></div>
          <div class="station gateway">
            <div class="device"><Waypoints :size="29" /></div>
            <strong>{{ gateway }}</strong>
            <small>{{ host }}</small>
          </div>
          <svg class="routes" viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
            <path v-for="(node,i) in nodes" :key="node.name" :d="routePath(i)" vector-effect="non-scaling-stroke" />
            <path v-if="activeIndex >= 0" :key="records.length" class="selected" vector-effect="non-scaling-stroke"
              :d="routePath(activeIndex)" pathLength="1" :style="{ stroke: color(activeIndex) }" />
          </svg>
          <div class="instances">
            <div v-if="!nodes.length" class="pending">{{ loading ? '正在读取节点…' : '等待节点响应' }}</div>
            <div v-for="(node,i) in nodes" :key="node.name" class="branch" :style="{ '--accent': color(i) }">
              <article :class="{ recent: last?.node === node.name }">
                <div class="node-line">
                  <Server :size="20" /><strong>{{ node.name }}</strong>
                  <span class="count"><b>{{ node.count }}</b> 次</span>
                  <span class="share">{{ node.share === null ? '—' : node.share + '%' }}</span>
                </div>
                <div class="bar"><div :style="{width: (node.share || 0) + '%'}"></div></div>
              </article>
            </div>
          </div>
        </div>

        <footer v-if="!error" aria-live="polite">
          <span class="light" :class="{ active: last?.node, failed: last?.issue }"></span>{{ message }}
        </footer>
      </section>
      <section v-if="tab === 'balance'" class="sequence">
        <header>
          <h3>本轮请求记录</h3>
          <span>已完成 {{ records.length }} / {{ batchSize }}<template v-if="records.some(r => r.issue)">　未归属 {{ records.filter(r => r.issue).length }} 次</template></span>
        </header>
        <ol>
          <li v-for="(record, i) in slots" :key="i" :class="{ waiting: running && i === records.length }"
            :style="record && { '--accent': color(nodes.findIndex(n => n.name === record.node)) }">
            <small>{{ String(i + 1).padStart(2, '0') }}</small>
            <template v-if="record">
              <b>{{ record.node || record.issue }}</b>
              <span>{{ record.ms }} ms</span>
            </template>
            <span v-else class="empty">{{ running && i === records.length ? '…' : '—' }}</span>
          </li>
        </ol>
        <p>节点取自响应头 <code>X-MES-Instance</code>，占比只统计本轮成功且能识别节点的请求。其他流量也会参与分配，结果可能不均分。</p>
      </section>
    </div>
  </div>
</template>

<style scoped src="./distributed.css"></style>
