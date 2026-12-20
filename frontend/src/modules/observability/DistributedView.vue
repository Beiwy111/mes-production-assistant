<script setup>
import { computed, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Database, GitBranch, Layers, MessagesSquare, Monitor, Network, Play, RotateCcw, Send, Server, Square, Waypoints } from 'lucide-vue-next'
import request from '@/utils/request'
import { batchSize, nodeColor as color, useLoadBalance } from './loadBalance'
import LoadBalanceMetrics from './LoadBalanceMetrics.vue'
import ReplicationPanel from './ReplicationPanel.vue'
import TracePanel from './TracePanel.vue'
import PlanDelivery from './PlanDelivery.vue'
import ServicePanel from './ServicePanel.vue'
import TopologyPanel from './TopologyPanel.vue'
import { Radio } from 'lucide-vue-next'
import '@/styles/workspace-fonts.css'
import './diagnostics.css'
import './lab.css'
import RemotePanel from './RemotePanel.vue'
import SessionPanel from './SessionPanel.vue'
import SocketPanel from './SocketPanel.vue'
import GraphPanel from './GraphPanel.vue'
import HostPanel from './HostPanel.vue'
import EvidencePanel from './EvidencePanel.vue'

const route = useRoute()
const router = useRouter()
const tabs = [
  ['topology', '系统架构拓扑', Waypoints],
  ['balance', '负载均衡', Network], ['replication', '读写分离', Database],
  ['trace', '请求全链路追踪', GitBranch], ['queue', '消息队列', MessagesSquare], ['cache', '缓存', Layers],
  ['remote','RMI 与 WebService',Server], ['session','分布式会话共享',Layers],
  ['realtime','WebSocket 实时推送',Radio], ['graph','Neo4j 数据同步',Network]
]
const tab = computed(() => tabs.find(([key]) => key === route.query.tab)?.[0] ?? 'topology')
const { loading, error, loadNodes, snapshot, gateway, records, nodes, running, start, stop } = useLoadBalance(request)
const host = window.location.host
const protocol = window.location.protocol === 'https:' ? 'HTTPS' : 'HTTP'
const selected = ref(null)
const balanceQuery=ref('inventory')
const focus = computed(() => records.value[selected.value] || records.value.at(-1))
const activeIndex = computed(() => nodes.value.findIndex(n => n.name === focus.value?.node))
function send(count) {
  selected.value = null
  start(count,balanceQuery.value)
}
function reset() {
  selected.value = null
  records.value = []
}
const slots = computed(() => Array.from({ length: batchSize }, (_, i) => records.value[i]))
const routePath = index => {
  const y = (index + 0.5) * 100 / nodes.value.length
  return 'M0 50 H16 C50 50 50 ' + y + ' 84 ' + y + ' H100'
}
const message = computed(() => {
  if (!focus.value) return ''
  if (focus.value.issue === '未标识') return '响应缺少 X-MES-Instance'
  if (focus.value.issue) return '请求' + focus.value.issue + ' · 未计入分布'
  const label = selected.value == null ? '最近响应' : '第 ' + (selected.value + 1) + ' 次'
  return label + ' · ' + focus.value.node + ' · ' + focus.value.ms + ' ms'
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
          @click="router.replace({ query: { tab: key } })">
          <component :is="icon" :size="17" />{{ name }}
        </button>
      </nav>

      <PlanDelivery v-if="tab === 'trace' || tab === 'queue'" :mode="tab" />
      <TopologyPanel v-if="tab === 'topology'" />
      <ReplicationPanel v-else-if="tab === 'replication'" />
      <TracePanel v-else-if="tab === 'trace'" />
      <ServicePanel v-else-if="tab === 'queue' || tab === 'cache'" :key="tab" :service="tab" />
      <RemotePanel v-else-if="tab==='remote'"/>
      <SessionPanel v-else-if="tab==='session'"/>
      <SocketPanel v-else-if="tab==='realtime'"/>
      <GraphPanel v-else-if="tab==='graph'"/>
      <section v-else class="balance-panel">
        <header class="controls">
          <div class="endpoint">
            <h3>请求分流</h3>
            <el-select v-model="balanceQuery" aria-label="分流业务" style="width:126px" :disabled="running" @change="reset">
              <el-option v-for="[key,name] in [['inventory','库存流水'],['quality','质检历史'],['production','生产报工'],['health','健康检查']]" :key="key" :value="key" :label="name"/>
            </el-select>
            <code><span>GET</span> /api/training/{{balanceQuery==='health'?'health':'history/'+balanceQuery}}</code>
          </div>
          <div class="buttons">
            <el-button :disabled="running || !records.length" @click="reset"><RotateCcw />重置</el-button>
            <el-button :disabled="running || loading || !!error" @click="send(1)"><Send />发送一次</el-button>
            <el-button v-if="running" type="danger" plain @click="stop"><Square />停止发送</el-button>
            <el-button v-else type="primary" :disabled="loading || !!error" @click="send(batchSize)">
              <Play />连续发送 {{ batchSize }} 次
            </el-button>
          </div>
        </header>

        <div v-if="error" class="notice" role="alert">
          {{ error }} <el-button size="small" @click="loadNodes">重试</el-button>
        </div>
        <div v-else class="traffic">
          <div class="station">
            <div class="device"><Monitor :size="21" /></div>
            <strong>浏览器</strong>
            <small>{{ running ? '正在发送' : records.length ? '已完成 ' + records.length + ' 次' : '等待发送' }}</small>
          </div>
          <div class="wire" aria-hidden="true"><span>{{ protocol }}</span><i v-if="running" :key="records.length"></i></div>
          <div class="station gateway">
            <div class="device"><Waypoints :size="21" /></div>
            <strong>{{ gateway }}</strong>
            <small>{{ host }}</small>
          </div>
          <svg class="routes" viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
            <path v-for="(node,i) in nodes" :key="node.name" :d="routePath(i)" vector-effect="non-scaling-stroke" />
            <path v-if="activeIndex >= 0" :key="records.length + '-' + activeIndex" class="selected" vector-effect="non-scaling-stroke"
              :d="routePath(activeIndex)" :style="{ stroke: color(activeIndex) }" />
          </svg>
          <div class="instances">
            <div v-if="!nodes.length" class="pending">{{ loading ? '正在读取节点…' : '等待节点响应' }}</div>
            <div v-for="(node,i) in nodes" :key="node.name" class="branch" :style="{ '--accent': color(i) }">
              <article :class="{ recent: focus?.node === node.name }">
                <div class="node-line">
                  <Server :size="17" /><strong>{{ node.name }}</strong>
                  <small v-if="snapshot?.nodes[i]" class="health" :class="{ degraded: snapshot.nodes[i].status !== '正常' }">
                    {{ snapshot.nodes[i].status }}
                  </small>
                  <span class="count">本轮 <b>{{ node.count }}</b> 次</span>
                  <span class="share">{{ node.share === null ? '—' : node.share + '%' }}</span>
                </div>
                <div class="bar"><div :style="{width: (node.share || 0) + '%'}"></div></div>
              </article>
            </div>
          </div>
        </div>
      </section>
      <section v-if="tab === 'balance' && (running || records.length)" class="sequence">
        <header>
          <div class="sequence-title">
            <h3>请求记录</h3>
            <span aria-live="polite" :class="{ failed: focus?.issue }">{{ message }}</span>
            <code v-if="selected != null && focus?.traceId">Trace ID　{{ focus.traceId }}</code>
          </div>
          <span>已完成 {{ records.length }} / {{ batchSize }}<template v-if="records.some(r => r.issue)">　未归属 {{ records.filter(r => r.issue).length }} 次</template></span>
        </header>
        <ol>
          <li v-for="(record, i) in slots" :key="i" :class="{ waiting: running && i === records.length }"
            :style="record && { '--accent': color(nodes.findIndex(n => n.name === record.node)) }">
            <button v-if="record" type="button" :disabled="running" :aria-pressed="i === selected"
              :aria-label="'第 ' + (i + 1) + ' 次 · ' + (record.node || record.issue) + ' · ' + record.ms + ' ms'"
              @click="selected = selected === i ? null : i">
              <small>{{ String(i + 1).padStart(2, '0') }}</small>
              <b>{{ record.node || record.issue }}</b>
              <span>{{ record.ms }} ms</span>
            </button>
            <template v-else>
              <small>{{ String(i + 1).padStart(2, '0') }}</small>
              <span class="empty">{{ running && i === records.length ? '…' : '—' }}</span>
            </template>
          </li>
        </ol>
      </section>
      <LoadBalanceMetrics v-if="tab === 'balance' && snapshot && !error" :snapshot="snapshot"
        :disabled="running || loading" :loading="loading" @refresh="loadNodes" />
      <HostPanel v-if="['balance','replication'].includes(tab)" :mode="tab"/>
      <EvidencePanel v-if="['queue','cache'].includes(tab)" :key="tab+'-data'" :mode="tab"/>
    </div>
  </div>
</template>

<style scoped src="./distributed.css"></style>
