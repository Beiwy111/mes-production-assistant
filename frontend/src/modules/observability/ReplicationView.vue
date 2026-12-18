<template>
  <main class="routing">
    <header>
      <div>
        <h2>数据库读写分离</h2>
        <p>同一历史查询执行两次，对照系统自动选库与指定主库的实际结果。</p>
      </div>
      <el-button type="primary" :loading="busy" @click="refresh">重新检测</el-button>
    </header>
    <el-alert v-if="error" :title="error" type="warning" :closable="false" />
    <el-skeleton v-else-if="busy" :rows="7" animated />
    <template v-else-if="sample">
      <div class="cards">
        <article>
          <small>主库 · 写入与最新查询</small>
          <strong>MySQL {{ sample.primary }}</strong>
          <p>本次仅查询，不执行写入</p>
        </article>
        <article>
          <small>从库 · 本次实际命中</small>
          <strong>{{ sample.replicas.length ? 'MySQL ' + sample.replicas.join('、') : '未命中' }}</strong>
          <p>普通查询中有 {{ hits }} / 3 次读取从库</p>
        </article>
        <article>
          <small>主从同步 · GTID 检查</small>
          <strong :class="sample.caughtUp ? 'ok' : 'warn'">{{ syncText }}</strong>
          <p>采样时间 {{ sample.time ? new Date(sample.time).toLocaleString('zh-CN', {hour12:false}) : '未知' }}</p>
        </article>
      </div>
      <el-alert v-if="!sample.consistent" type="error" :closable="false"
        title="数据库编号与路由结果不一致，请检查数据源配置。" />
      <el-alert v-else-if="hits < 3 || !sample.caughtUp" type="warning" :closable="false"
        title="部分查询走了主库或复制尚未确认。刚登录、刚写入或从库落后时可能优先读主库，请稍后再检测。" />
      <section>
        <h3>查询记录</h3>
        <p>编号取自同一读事务的 @@server_id。mes-a、mes-b 是处理请求的应用节点。</p>
        <div class="scroll">
          <table>
            <thead><tr><th>业务 / 数据表</th><th>普通查询</th><th>指定主库查询</th></tr></thead>
            <tbody>
              <tr v-for="item in sample.rows" :key="item.kind">
                <td><b>{{ item.label }}</b><code>{{ item.table }}</code></td>
                <td v-for="(read, index) in [item.normal, item.fresh]" :key="index">
                  <span :class="read.route">{{ read.route === 'replica' ? '从库' : '主库' }} {{ read.id }}</span>
                  {{ read.node || '节点未知' }} · {{ read.count }} 条
                  <code v-if="read.trace" :title="read.trace">请求 {{ read.trace.slice(0, 12) }}</code>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <p>每次最多返回 100 条。两次查询之间可能有新业务提交，条数不能代替复制状态检查。</p>
      </section>
      <footer>普通查询允许走从库。指定主库查询携带 X-MES-Primary 请求头，模拟刚提交后查最新数据的情形。请求编号前 12 位可以和终端日志对照。</footer>
    </template>
  </main>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import request from '@/utils/request'
import { sampleRouting } from './replication.js'

const sample = ref(null)
const busy = ref(false)
const error = ref('')
const controller = new AbortController()
const hits = computed(() => sample.value?.rows.filter(row => row.normal.route === 'replica').length || 0)
const syncText = computed(() => {
  if (sample.value.caughtUp) return '已追平'
  return ({ LAGGING: '复制落后', UNREACHABLE: '从库不可达' })[sample.value.state] || '未确认追平'
})

async function refresh() {
  if (busy.value) return
  busy.value = true
  sample.value = null
  error.value = ''
  try {
    sample.value = await sampleRouting(request, controller.signal)
  } catch {
    error.value = '未取得读库数据。请确认已用管理员登录实训环境，并启用运行指标和主从数据源。'
  } finally {
    busy.value = false
  }
}
onMounted(refresh)
onUnmounted(() => controller.abort())
</script>

<style scoped>
.routing{max-width:1200px;margin:0 auto;color:#192f4b;display:grid;gap:18px;padding:20px}
header{display:flex;align-items:center;justify-content:space-between;gap:14px;flex-wrap:wrap}
h2,h3,p{margin:0}
h2{font-size:23px}
h3{font-size:17px}
p,footer,small,code{color:#536984;font-size:14px;line-height:1.6}
p{margin-top:6px}
.cards{display:grid;gap:16px;grid-template-columns:repeat(3,minmax(0,1fr))}
article,section{background:#fff;border:1px solid #dfe6f0;border-radius:14px;padding:20px}
strong{display:block;margin-top:9px;font-size:25px;font-weight:650}
.scroll{overflow:auto}
table{margin:18px 0 12px;border-collapse:collapse;width:100%;text-align:left;white-space:nowrap}
th,td{padding:13px 18px;border-bottom:1px solid #e6edf4;font-size:15px}
th{background:#f3f7fc;color:#405775}
code{display:block;font-size:13px;margin-top:6px;user-select:all}
span{display:inline-block;padding:4px 9px;border-radius:6px;margin-right:10px;font-weight:600}
.primary{background:#eaf1ff;color:#2153ae}
.replica,.ok{color:#08745b}
.replica{background:#e1f7f0}
.warn{color:#a25611}
@media(max-width:840px){.cards{grid-template-columns:1fr}.routing{padding:8px}article,section{padding:14px}}
</style>
