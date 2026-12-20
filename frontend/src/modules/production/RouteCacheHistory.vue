<script setup>
import { computed, ref } from 'vue'
import { ArrowUpRight, Database, Layers } from 'lucide-vue-next'
import { useUserStore } from '@/stores/user'
import { outcomes, recentRouteQueries } from './routeCache.js'

const props = defineProps({ receipt: Object })
const user = useUserStore()
const expanded = ref(false)
const rows = computed(() => {
  const current = props.receipt
  const history = recentRouteQueries(user.userInfo)
  if (!current || expanded.value) return history.length ? history : current ? [current] : []
  const previous = history.find(item => item.at !== current.at && item.keyId === current.keyId && current.keyId)
  return previous ? [current, previous] : [current]
})
const clock = new Intl.DateTimeFormat('zh-CN', {hourCycle:'h23', hour:'2-digit', minute:'2-digit', second:'2-digit', fractionalSecondDigits:3})
</script>

<template>
  <div class="route-history" :class="{ compact: receipt }">
    <header>
      <h3>{{ receipt ? '查询来源' : '工艺路线查询' }}</h3>
      <span v-if="!receipt || expanded">本标签页 · 最近 10 次</span>
      <button v-if="receipt" type="button" :aria-expanded="expanded" @click="expanded = !expanded">
        {{ expanded ? '收起' : '查询记录' }}
      </button>
      <router-link v-else to="/production/process-setup?tab=route">查询工艺路线 <ArrowUpRight :size="15" /></router-link>
    </header>
    <div v-if="rows.length" class="route-scroll" aria-live="polite">
      <table>
        <thead v-if="!receipt || expanded">
          <tr><th>时间</th><th>条件</th><th>结果来源</th><th>返回</th><th>节点</th><th>查询耗时</th><th>缓存标识</th></tr>
        </thead>
        <tbody>
          <tr v-for="(row,i) in rows" :key="i">
            <td>{{ receipt && !expanded ? (i ? '上次' : '本次') : clock.format(row.at) }}</td>
            <td v-if="!receipt || expanded" class="filter" :title="row.filter">{{ row.filter }}</td>
            <td><span class="origin" :class="row.outcome">
              <component :is="row.outcome === 'HIT' ? Layers : Database" :size="15" />{{ outcomes[row.outcome] }}
            </span></td>
            <td>{{ row.count }} 条</td><td>{{ row.node }}</td>
            <td>{{ row.durationMs }} ms</td>
            <td><code>{{ row.keyId || '—' }}</code></td>
          </tr>
        </tbody>
      </table>
    </div>
    <div v-else class="empty">当前标签页暂无工艺路线查询记录</div>
  </div>
</template>

<style scoped>
.route-history { background:#fff; border:1px solid #dfe5ef; border-radius:8px; padding:14px 18px; min-width:0; color:#283954; font-size:13px; font-variant-numeric:tabular-nums; }
.compact { margin-top:10px; padding:10px 14px; background:#f8faff; }
header, a, .origin { display:flex; align-items:center; gap:7px; }
header { flex-wrap:wrap; }
h3 { margin:0; font-size:15px; font-weight:500; }
header span, .empty, th { color:#66768d; font-weight:400; }
a, button { text-decoration:none; font:inherit; margin-left:auto; padding:3px; border:0; background:none; cursor:pointer; color:#2952e3; }
.route-scroll { overflow-x:auto; margin-top:6px; }
table { width:100%; white-space:nowrap; text-align:left; border-collapse:collapse; }
th, td { padding:7px 10px; border-bottom:1px solid #e5ebf4; }
tr:last-child td { border:0; }
.filter { max-width:260px; text-overflow:ellipsis; overflow:hidden; }
.origin { color:#3157ba; }
.HIT { color:#047661; }
.FALLBACK { color:#a25109; }
.empty { padding:21px 0; text-align:center; }
</style>
