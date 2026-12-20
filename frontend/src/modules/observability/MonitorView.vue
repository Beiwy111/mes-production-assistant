<script setup>
import {computed,ref} from 'vue'
import {useRoute,useRouter} from 'vue-router'
import {Activity,Boxes,ChartColumn,History,ScrollText,ArrowLeft} from 'lucide-vue-next'
import OperationsView from './OperationsView.vue'
import OperationsLogs from './OperationsLogs.vue'
import HostPanel from './HostPanel.vue'
import EvidencePanel from './EvidencePanel.vue'
import './lab.css'
import '@/styles/workspace-fonts.css'
import {logFilter} from './diagnostics'
const route=useRoute(),router=useRouter()
const tabs=[['overview','实时概览',Activity],['docker','Docker 容器监控',Boxes],['performance','性能优化对比',ChartColumn],['fault','故障与恢复',History],['logs','日志分析',ScrollText]]
const tab=computed(()=>route.path==='/system/components'?'components':tabs.find(([k])=>k===route.query.tab)?.[0]||'overview')
const logs=ref(null)
function loadLogs(){logs.value?.open(logFilter(String(route.query.eventId||route.query.traceId||''))||{})}
</script>
<template>
<div class="distributed">
  <div class="monitor-content">
    <header class="heading"><h2>{{route.meta.title}}</h2><router-link to="/system/distributed"><ArrowLeft :size="16"/>分布式运行监控</router-link></header>
    <nav v-if="tab!=='components'" aria-label="运行监控模块"><button v-for="[key,name,icon] in tabs" type="button" :key="key" :aria-pressed="tab===key" @click="router.replace({query:{tab:key}})"><component :is="icon" :size="17"/>{{name}}</button></nav>
    <EvidencePanel v-if="tab==='components'" mode="components"/>
    <div v-else-if="tab==='logs'" class="logs-card"><OperationsLogs ref="logs" :key="route.fullPath" @vue:mounted="loadLogs"/></div>
    <HostPanel v-else-if="tab!=='overview'" :mode="tab" :key="tab"/>
    <OperationsView v-if="tab==='overview'||tab==='fault'" :key="tab" :fault-only="tab==='fault'"/>
  </div>
</div>
</template>
<style scoped src="./distributed.css"></style>
<style scoped>
.logs-card{padding:16px;background:white;border:1px solid var(--line);border-radius:12px}
</style>
