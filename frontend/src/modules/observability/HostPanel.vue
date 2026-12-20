<script setup>
import {computed,ref,onMounted} from 'vue'
import {useHost,time} from './lab'
import {Box,Activity,Server,Clock} from 'lucide-vue-next'
const props=defineProps({mode:String})
const modeProp=computed(()=>props.mode)
const {sample,busy,error,refresh}=useHost()
const strategy=ref(props.mode==='fault'?'fail':'rr'), mode=ref('single'),users=ref(10),asset=ref(null)
const nginx=computed(()=>sample.value.nginx)
const streams=computed(()=>{
  const n=nginx.value
  if(!n)return []
  if(strategy.value==='ip')return n.clients.map((r,i)=>['客户端 '+(i+1),r])
  if(strategy.value==='least')return [[n.held+' 长连接期间',n.least]]
  if(strategy.value==='fail')return [['mes-b 停机期间',n.fail]]
  return [['认证请求',n.rr]]
})
const containers=computed(()=>sample.value.containers||[])
const running=computed(()=>containers.value.filter(r=>r.state==='running').length)
const lag=computed(()=>sample.value.lag||[])
const peak=computed(()=>Math.max(1,...lag.value.map(r=>r[1]||0)))
const comparison=computed(()=>sample.value.performance?.find(r=>r.users===users.value&&r.mode===mode.value))
const bars=computed(()=>{
  const r=comparison.value
  if(!r)return []
  return [['质检 P95',r.qualityBeforeP95Ms,r.qualityAfterP95Ms,'ms'],['混合 P95',r.beforeP95Ms,r.afterP95Ms,'ms'],['吞吐量',r.beforeRps,r.afterRps,'请求/秒']]
})
async function checkAsset(){
  const src=document.querySelector('script[type="module"][src]')?.src
  if(!src||new URL(src).origin!==location.origin)return
  try {
    const started=performance.now()
    const res=await fetch(src,{cache:'reload'})
    if(!res.ok)return
    const size=(await res.arrayBuffer()).byteLength
    const network=performance.now()-started
    const second=performance.now()
    const again=await fetch(src,{cache:'default'})
    if(!again.ok)throw new Error()
    await again.arrayBuffer()
    const repeat=performance.now()-second
    await new Promise(resolve=>setTimeout(resolve,50))
    const timings=performance.getEntriesByName(src).filter(e=>e.initiatorType==='fetch'&&e.startTime>=started-0.5)
    const wire=Number(res.headers.get('content-length'))||timings[0]?.encodedBodySize
    const timing=timings[1]
    const cached=!timing?'未取得传输记录':timing.transferSize===0&&timing.decodedBodySize>0?'浏览器缓存命中':'网络传输'
    asset.value={url:new URL(src).pathname,size,wire,network:network.toFixed(1),repeat:repeat.toFixed(1),cached,
      encoding:res.headers.get('content-encoding')||'identity',cache:res.headers.get('cache-control')}
  }catch{asset.value=null}
}
onMounted(()=>{if(props.mode==='performance')checkAsset()})
</script>
<template>
<div class="lab" :style="{marginTop:['balance','replication'].includes(modeProp)?'16px':''}">
  <section v-if="error"><div role="alert">{{error}} <el-button @click="refresh">重试</el-button></div></section>
  <section v-if="modeProp==='docker'">
    <header><h3>Docker 容器 · MES 实训环境</h3><div class="actions"><small>采样 {{time(sample.at)}}</small><el-button :loading="busy" @click="refresh">读取最新采样</el-button></div></header>
    <div class="tiles">
      <article><Box/><small>项目容器</small><strong>{{sample.containers?containers.length:'—'}}</strong></article>
      <article><Activity/><small>运行中</small><strong>{{sample.containers?running:'—'}}</strong></article>
      <article><Server/><small>未运行</small><strong>{{sample.containers?containers.length-running:'—'}}</strong></article>
      <article><Clock/><small>健康检查异常</small><strong>{{sample.containers?containers.filter(r=>r.status.includes('unhealthy')).length:'—'}}</strong></article>
    </div>
    <div v-if="!containers.length" class="empty">暂无容器采样</div>
    <div v-else class="scroll" style="max-height:none"><table><thead><tr><th>服务</th><th>状态 / 运行时间</th><th>CPU</th><th>内存 / 上限</th><th>内存占用</th></tr></thead>
    <tbody><tr v-for="c in containers" :key="c.service">
      <td><strong>{{c.service}}</strong></td><td><b :class="{warn:c.state!=='running'||c.status.includes('unhealthy')}">{{c.status}}</b></td><td>{{c.cpu||'—'}}</td><td>{{c.memory||'—'}}</td>
      <td><div class="actions">{{c.percent||'—'}}<div class="track" v-if="c.percent"><i :style="{width:c.percent}"></i></div></div></td>
    </tr></tbody></table></div>
  </section>
  <section v-if="modeProp==='balance'||modeProp==='fault'">
    <header><h3>Nginx 分流与恢复 · 验收回放</h3>
      <select v-model="strategy" aria-label="历史策略"><option value="rr">轮询</option><option value="least">最少连接</option><option value="ip">IP 哈希</option><option value="fail">故障转移</option></select>
    </header>
    <div v-if="!nginx" class="empty">暂无 Nginx 验收记录</div>
    <div v-for="[name,items] in streams" :key="name" class="strip"><strong>{{name}}</strong>
      <div class="rail"><span v-for="(n,i) in items" :key="i" :class="{alt:n==='mes-b'}" :style="{animationDelay:i*.12+'s'}">{{n}}</span></div>
    </div>
    <footer v-if="nginx && strategy==='fail'"><span>原登录会话 · {{nginx.fail.length}} 次响应</span><b>{{nginx.back?'mes-b 恢复后重新加入':'恢复未确认'}}</b></footer>
  </section>
  <section v-if="modeProp==='replication'">
    <header><h3>主从复制延迟</h3><div class="actions"><small>Seconds_Behind_Source</small><b>{{lag.at(-1)?.[1]??'—'}} 秒</b></div></header>
    <div class="lag">
      <div v-for="[t,n] in lag" :key="t" :title="time(t)+' · '+(n??'未知')+' 秒'" :style="{height:n==null?'100%':(4+90*n/peak)+'%',background:n==null?'#d0d7e3':n?'#e9983e':'#008673'}"></div>
    </div>
    <footer><span>{{time(lag[0]?.[0])}}</span><span>{{lag.length}} 次采样 · 绿色 0 秒 / 橙色延迟 / 灰色未知</span><span>{{time(sample.at)}}</span></footer>
  </section>
  <template v-if="modeProp==='performance'">
    <section><header><div><h3>质检批量查询优化 · JMeter 历史压测</h3><small>同一实训数据集 · 每轮 10 秒</small></div>
      <div class="actions"><select v-model="mode" aria-label="压测部署"><option value="single">单节点</option><option value="round-robin">双节点轮询</option></select>
      <select v-model="users" aria-label="并发用户"><option v-for="n in [1,5,10]" :key="n" :value="n">{{n}} 并发</option></select></div></header>
      <div v-if="!comparison" class="empty">暂无相应压测记录</div>
      <template v-for="[name,a,b,unit] in bars" :key="name">
        <div class="compare" v-for="(n,i) in [a,b]" :key="i"><span>{{name}} · {{i?'优化后':'优化前'}}</span><div class="track"><i :class="{green:i}" :style="{width:100*n/Math.max(1,a,b)+'%'}"></i></div><strong>{{n}} {{unit}}</strong></div>
      </template>
      <footer v-if="comparison">请求错误 {{comparison.errorsBefore}} → {{comparison.errorsAfter}}<b>质检 P95 降低 {{((1-comparison.qualityAfterP95Ms/comparison.qualityBeforeP95Ms)*100).toFixed(1)}}%</b></footer>
    </section>
    <section>
      <header><h3>前端资源传输 · 实时检测</h3><el-button @click="checkAsset">重新测量</el-button></header>
      <template v-if="asset">
        <div class="compare" v-for="[label,v] in [['解压后',asset.size],[asset.encoding,asset.wire]]" :key="label"><span>{{label}}</span><div class="track"><i :style="{width:100*v/asset.size+'%'}"></i></div>{{v?(v/1024).toFixed(1)+' KB':'—'}}</div>
        <div class="strip"><span>强制加载 {{asset.network}} ms</span><span>再次访问 {{asset.repeat}} ms</span><b>{{asset.cached}}</b></div>
        <footer><code>{{asset.url}}</code>{{asset.cache}}</footer>
      </template>
      <div v-else class="empty">尚未取得入口资源大小</div>
    </section>
  </template>
</div>
</template>
<style scoped>
.lag{display:flex;align-items:end;height:90px;gap:2px;padding:10px 18px;background:repeating-linear-gradient(0deg,#fff,#fff 24px,#eff3fb 25px)}
.lag div{flex:1;max-width:52px;border-radius:2px}
@media(prefers-reduced-motion:no-preference){.rail span{animation:enter .22s both}}
@keyframes enter{from{opacity:.2;transform:translateX(-8px)}}
</style>
