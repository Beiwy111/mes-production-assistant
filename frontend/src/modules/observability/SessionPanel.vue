<script setup>
import {computed,ref} from 'vue'
import {useUserStore} from '@/stores/user'
import request from '@/utils/request'
import {reports,traceHistory} from './diagnostics'
import {useLab} from './lab'
const rows=ref([]),user=useUserStore()
const nodes=computed(()=>new Set(rows.value.map(r=>r.node).filter(Boolean)))
const {busy,error,refresh}=useLab(async signal=>{
  rows.value=[]
  const session=user.token
  for(let i=0;i<6;i++){
    const r=await traceHistory(request,Object.keys(reports)[i%3],signal)
    if(signal.aborted)return
    if(!session||user.token!==session)throw new Error('会话已切换，请重新核验')
    rows.value.push(r)
    if(i<5)await new Promise(resolve=>setTimeout(resolve,320))
  }
})
</script>
<template>
<div class="lab">
  <section>
    <header><h3>Redis 登录态共享</h3><el-button type="primary" :loading="busy" @click="refresh">连续核验 6 次</el-button></header>
    <div v-if="error" role="alert">{{error}}</div>
    <div class="tiles route">
      <article><small>当前用户</small><strong>{{user.userInfo?.username||'当前管理员'}}</strong></article>
      <article><small>同一登录会话</small><strong>{{rows.length}} 次鉴权通过</strong></article>
      <article v-for="name in nodes" :key="name"><small>{{name}}</small><strong>{{rows.filter(r=>r.node===name).length}} 次响应</strong></article>
    </div>
    <footer><span>Redis 会话校验 · 生产 / 质检 / 仓储</span><b>{{nodes.size>1?'同一会话已跨节点验证':'等待其他节点响应'}}</b></footer>
  </section>
  <section><header><h3>鉴权请求记录</h3></header>
    <div class="scroll"><table><thead><tr><th>业务</th><th>处理节点</th><th>业务码</th><th>返回条数</th><th>往返</th><th>请求编号</th></tr></thead>
    <tbody><tr v-for="r in rows" :key="r.traceId"><td>{{reports[r.kind]}}</td><td>{{r.node}}</td><td><b>{{r.code}}</b></td><td>{{r.count}}</td><td>{{r.ms}} ms</td><td><code>{{r.traceId}}</code></td></tr></tbody></table></div>
  </section>
</div>
</template>
