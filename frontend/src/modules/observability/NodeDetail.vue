<script setup>
import {computed} from 'vue'
import {date} from './lab'
import {queryLinks} from './topology'
const props=defineProps({node:Object,at:Number,neighbors:{type:Array,default:()=>[]},records:{type:Array,default:()=>[]},flow:Object})
defineEmits(['close','select'])
const c=computed(()=>props.node.container)
const requests=computed(()=>props.records.filter(r=>queryLinks(r).some(k=>k.split('>').includes(props.node.id))).slice(0,5))
const destination=computed(()=>({
  'mes-a':'balance','mes-b':'balance',nginx:'balance','mysql-primary':'replication','mysql-replica':'replication',
  'integration-service':'remote','notification-service':'queue',outbox:'queue',rabbitmq:'queue',redis:'session',memcached:'cache',
  ws:'realtime',neo4j:'graph','graph-sync':'graph',web:'trace'
})[props.node.id])
</script>
<template>
<el-drawer :model-value="true" :title="node.name" size="min(440px,96vw)" append-to-body @close="$emit('close')">
 <div class="details">
   <div class="status"><strong>{{node.status}}</strong><span>{{date(at)}}</span></div>
   <code v-if="c">{{c.name}}</code>
   <small>{{node.role}}</small>
   <div v-if="c" class="stats">
    <article><small>CPU</small><strong>{{c.cpu||'—'}}</strong></article>
    <article><small>内存占用</small><strong>{{c.percent||'—'}}</strong></article>
    <article><small>进程 / 线程</small><strong>{{c.pids||'—'}}</strong></article>
   </div>
   <dl v-if="c||node.probe">
     <template v-if="c"><dt>容器状态</dt><dd>{{c.status}}</dd>
     <dt>内存 / 上限</dt><dd>{{c.memory||'—'}}</dd>
     <dt>网络接收 / 发送</dt><dd>{{c.net||'—'}}</dd></template>
     <template v-if="node.probe"><dt>接口检测</dt>
       <dd>{{node.probe.code===401?'鉴权入口可达 · 401':node.probe.code?'HTTP '+node.probe.code:'未响应'}} · {{node.probe.ms}} ms</dd>
     </template>
   </dl>
   <h4>业务数据</h4>
   <dl><template v-for="[label,value,unit] in node.rows" :key="label"><dt>{{label}}</dt><dd>{{value==null?'—':value+' '+(unit||'')}}</dd></template></dl>
   <template v-if="neighbors.length">
    <h4>关联节点</h4>
    <div class="buttons"><button type="button" v-for="n in neighbors" :key="n.id" @click="$emit('select',n.id)">{{n.name}}</button></div>
   </template>
   <template v-if="requests.length">
    <h4>最近关联请求</h4>
    <div v-for="(r,i) in requests" :key="i" class="request"><small>{{r.time}}</small>{{r.label}}<b>{{r.ms}} ms</b></div>
   </template>
   <router-link v-if="destination" :to="{path:'/system/distributed',query:{tab:destination}}">查看专项监控 →</router-link>
   <router-link v-else-if="node.id==='operations-monitor'" to="/system/operations">查看运行监控 →</router-link>
 </div>
</el-drawer>
</template>
<style scoped>
.details{display:grid;gap:12px;font-size:14px;color:#183153;font-variant-numeric:tabular-nums}
.status,.request,.buttons{display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.status,.request{justify-content:space-between}
.status strong{color:#2953ba;background:#ebf2ff;border-radius:6px;padding:5px 10px}
code{overflow-wrap:anywhere;color:#304d75}
.status span,small,dt{font-size:13px;color:#526784}
.stats{display:grid;grid-template-columns:repeat(3,1fr);gap:8px}
article{background:#f4f8ff;border:1px solid #dfebfb;padding:12px;border-radius:8px;display:grid;gap:5px}
article strong{font-size:17px}
h4,dl,dd{margin:0}
h4{padding-top:14px;border-top:1px solid #dfe8f5;font-size:15px}
dl{display:grid;grid-template-columns:auto minmax(0,1fr);gap:10px}
dd{overflow-wrap:anywhere;text-align:right}
button,a{color:#1d52c2;cursor:pointer;text-decoration:none}
button{background:#f3f7ff;border:1px solid #d1def7;border-radius:6px;padding:6px 10px}
button:hover{border-color:currentColor}
</style>
