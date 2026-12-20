<script setup>
import {computed,ref,watch,onBeforeUnmount} from 'vue'
import {Monitor,Waypoints,Server,Database,Layers,Network,MessagesSquare,Radio,Workflow,Bot,Files,Activity,Bell,
  Boxes,Cable,Mail,ScanFace,ScanEye,Cloud,Play,Pause} from 'lucide-vue-next'
import {logical} from './topology'
import {agentEdges,callLabel,sourceName,waveName,connector,dependencyPath} from './deploymentMap'
const icons={Monitor,Waypoints,Server,Database,Layers,Network,MessagesSquare,Radio,Workflow,Bot,Files,Activity,Bell,
  Boxes,Cable,Mail,ScanFace,ScanEye,Cloud}
const props=defineProps({group:Object,edges:Array,agents:Object,live:Array,events:Array,focusId:String,tracking:Boolean})
defineEmits(['select'])
const isAgent=computed(()=>props.group.id==='agents')
const examples=computed(()=>props.agents?.examples||[])
const selection=ref(''),wave=ref(0),replaying=ref(false)
const run=computed(()=>examples.value.find(r=>runId(r)===selection.value))
const waves=computed(()=>[...new Set(run.value?.calls.map(c=>c.wave)||[])])
const activeStep=computed(()=>run.value?.calls.filter(c=>c.wave===wave.value).map(c=>callLabel(c)+' '+c.ms+' ms').join(' · '))
function runId(r){return r.source+'-'+r.at}
function title(r){
  const label=r.calls.some(c=>c.wave===5)?'质量 → 设备 → 质量复核':r.calls.map(callLabel).join(' / ')
  return sourceName(r.source)+' · '+new Date(r.at).toLocaleString('zh-CN',{hour12:false})+' · '+label
}
let timer
function stop(){clearTimeout(timer);replaying.value=false;wave.value=0}
function replay(){
  if(replaying.value){stop();return}
  if(!run.value)selection.value=runId(examples.value.find(r=>r.calls.some(c=>c.wave===5))||examples.value[0])
  replaying.value=true
  function step(i){
    if(!waves.value[i])return stop()
    wave.value=waves.value[i]
    timer=setTimeout(()=>step(i+1),2700)
  }
  step(0)
}
watch(run,r=>{if(!r){stop();selection.value=''}})
onBeforeUnmount(stop)
const hovering=ref('')
const focus=computed(()=>props.focusId||hovering.value)
const paths=computed(()=>{
  if(props.tracking)return props.edges
  const calls=isAgent.value?agentEdges(props.agents,run.value,wave.value):[]
  return [...props.edges,...calls].map(e=>{
    const highlighted=[e.from,e.to].includes(focus.value)
    const bridge=e.bridge&&calls.some(c=>c.from==='agent-runtime'&&c.to==='EQUIPMENT'&&c.active)
    const kind=props.live.includes(e.key)?'live':props.events.includes(e.key)?'history':
      e.active||bridge?'agent':highlighted?'focus':'idle'
    return {...e,kind}
  })
})
const highlights=computed(()=>{
  const ids={}
  for(const e of paths.value)if(e.kind!=='idle')for(const id of [e.from,e.to]){
    if(e.kind!=='focus'||!ids[id])ids[id]=e.kind
  }
  return ids
})
const routes=computed(()=>{
  const byId=new Map(props.group.nodes.map(n=>[n.id,n]))
  const result=[]
  for(const e of paths.value){
    const a=byId.get(e.from),b=byId.get(e.to)
    if(!a||!b||e.secondary&&e.kind==='idle')continue
    const review=e.key==='agent-runtime>QUALITY'||e.key==='assistant-runtime>QUALITY'
    const path=review?'M652 246 C710 246 734 208 805 208 H948 Q975 208 975 191':
      e.path||(a.container&&b.container?dependencyPath(a,b):connector(a,b))
    result.push({...e,path,x:review?885:(a.x+b.x)/2+89,y:(a.y+b.y)/2+35})
  }
  return result
})
// Connectors and cards share coordinates. Text stays at the browser's normal font size.
const height=computed(()=>props.group.height-40)
function position(x,y){
  return {left:x/props.group.width*100+'%',top:y/height.value*100+'%'}
}
function healthy(n){return ['运行中','健康','接口可达','有成功记录'].includes(n.status)}
</script>
<template>
<div class="system-map" :data-group="group.id" :class="{agents:isAgent}">
  <div v-if="isAgent&&!tracking" class="run-tools">
       <select data-control aria-label="Agent 调用记录" v-model="selection" @change="stop">
        <option value="">{{agents?'历史汇总 · 实训与本机 MES':'暂无调用采样'}}</option>
        <option v-for="r in examples" :key="runId(r)" :value="runId(r)">{{title(r)}}</option>
       </select>
       <button data-control class="replay" :disabled="!examples.length" @click="replay">
        <component :is="replaying?Pause:Play"/>{{replaying?'结束回放':'回放调用'}}
       </button>
       <small v-if="wave">{{waveName(wave)}} · {{activeStep}}</small>
       <small v-else>{{run?'单次运行 · 实际耗时':'每套最多 1000 次成功运行'}}</small>
  </div>
  <div class="scroll-map">
    <div class="diagram" :class="{primary:['core','agents'].includes(group.id)}"
         :style="{'--base':group.width+'px','--height':height+'px','--card':178/group.width*100+'%','--row':70/height*100+'%'}">
      <svg width="100%" height="100%" :viewBox="'0 0 '+group.width+' '+height" preserveAspectRatio="none" aria-hidden="true">
       <path v-for="e in routes.filter(e=>e.kind==='idle')" :key="e.key" :d="e.path" class="edge"/>
       <g v-for="e in routes.filter(e=>e.kind!=='idle')" :key="e.key" :class="e.kind" :data-edge="e.key">
        <path :d="e.path" class="glow"/>
        <path :d="e.path" class="line"/>
        <template v-if="!['focus','returned','stopped'].includes(e.kind)">
         <path :d="e.path" class="pulse"/>
         <circle r="5" :fill="e.kind==='history'?'#ff7135':'#ffaf19'" stroke="white" stroke-width="1.8">
           <animateMotion :path="e.path" dur="1.45s" repeatCount="indefinite"/>
         </circle>
        </template>
       </g>
      </svg>
      <span v-for="e in routes.filter(e=>e.label)" :key="'label'+e.key" class="call" :style="position(e.x,e.y)">{{e.label}}</span>
      <button v-for="n in group.nodes" :key="n.id" class="node" :data-node="n.id"
       :class="[highlights[n.id],{chosen:focusId===n.id}]" :style="position(n.x,n.y)" type="button"
       :aria-label="n.name+' · '+n.status+' · 查看详情'" :title="[n.name,n.note,n.container?.name||n.role,n.status].join(' · ')"
       @pointerenter="hovering=n.id" @pointerleave="hovering=''" @click="$emit('select',n.id)">
       <span><component :is="icons[n.icon]"/><strong>{{n.name}}</strong>
        <i v-if="!logical.includes(n.id)&&(!tracking||n.container)" :class="{off:!healthy(n),record:n.status==='有成功记录'}" :title="n.status"></i>
       </span>
       <small>{{n.note}}</small>
      </button>
    </div>
  </div>
</div>
</template>
<style scoped>
.system-map{color:#1a3256;font-size:14px;font-variant-numeric:tabular-nums;background:#f7faff}
.run-tools,.node span,.replay{display:flex;align-items:center;gap:8px}
.run-tools{padding:12px 16px;flex-wrap:wrap;background:white;border-bottom:1px solid #e7e5f4}
.run-tools small{color:#635987;font-size:13px}
.run-tools select{max-width:min(100%,460px);text-overflow:ellipsis;font-size:14px}
.replay{font:inherit;font-size:14px;background:#6641c5;color:white;padding:0 13px;border:none;border-radius:6px;min-height:33px;cursor:pointer}
.replay:disabled{cursor:default;opacity:.5}
.replay svg{width:16px;height:16px}
.scroll-map{overflow-x:auto;container-type:inline-size}
.agents .scroll-map{background:#faf9ff}
.diagram{position:relative;width:min(100%,var(--base));height:var(--height);min-width:min(960px,var(--base));margin:auto}
.diagram.primary{width:100%;max-width:1520px;height:clamp(410px,36cqw,540px)}
.agents .diagram.primary{min-width:740px;height:clamp(334px,30cqw,448px)}
.diagram>svg{position:absolute;inset:0;pointer-events:none}
.call{position:absolute;transform:translate(-50%,-50%);font-size:13px;line-height:22px;color:#542baa;padding:0 9px;background:#fff;border:1px solid #ccbef4;border-radius:6px;white-space:nowrap}
path{fill:none;stroke-linecap:round;stroke-linejoin:round}
.edge{stroke:#aabfdd;stroke-width:1.9;stroke-dasharray:4 5}
.live{color:#215be6;--shine:#65f8ff}
.history{color:#e57514;--shine:#ffe687}
.agent{color:#7746db;--shine:#e8d3ff}
.focus{color:#7691bd}
.glow{stroke:currentColor;stroke-width:11;opacity:.15}
.line{stroke:currentColor;stroke-width:4}
.focus .line{stroke-width:2.5}
.pulse{stroke:var(--shine);stroke-width:2;stroke-dasharray:12 23;animation:stream .7s linear infinite}
@keyframes stream{to{stroke-dashoffset:-35}}
.node{box-sizing:border-box;position:absolute;z-index:2;font:inherit;cursor:pointer;width:var(--card);height:var(--row);background:white;border:1.3px solid #c8d6ea;border-radius:9px;text-align:left;display:grid;grid-template-columns:minmax(0,1fr);align-content:center;gap:5px;padding:0 11px;color:#152c4e;box-shadow:0 2px 4px #1d4f9210;transition:background .18s,border .18s}
.node span{font-size:15px;gap:6px}
.node strong,.node small{overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
.node strong{font-weight:500}
.node span svg{width:18px;height:18px;color:#2b61cc}
.agents .node span svg{color:#7042d8}
.node small{font-size:14px;color:#49607e}
.node i{margin-left:auto;width:7px;height:7px;flex-shrink:0;background:#009a7b;border-radius:50%;box-shadow:0 0 0 3px #009a7b14}
.node i.off{background:#d98a2e;box-shadow:0 0 0 3px #ffe9cd}
.node i.record{background:#7953da;box-shadow:0 0 0 3px #7953da24}
.node.live{background:#edf4ff;border:2px solid #235fee}
.node.history{background:#fff7e9;border:2px solid #ed8823}
.node.agent{background:#f4efff;border:2px solid #895be5}
.flowing{color:#235fee;--shine:#6effff}
.flowing .line{stroke-width:6}
.flowing .pulse{stroke-width:3}
.returned{color:#008c74}
.stopped{color:#c65836}
.node.flowing{background:#ebf3ff;border:2px solid #235fee}
.node.returned{background:#ecfbf7;border:2px solid #00987b}
.node.stopped{background:#fff4ed;border:2px solid #c65836}
.diagram:has(.flowing) .call,.diagram:has(.returned) .call{color:#214a8a;background:#f8fbff;border-color:#abbfe3}
.node:hover,.node:focus-visible,.node.chosen{outline:3px solid #7ca7f869;outline-offset:2px;border-color:#265ce0}
.agents .node{width:21%;margin-left:calc((var(--card) - 21%) / 2)}
@container(max-width:1100px){
  .node{padding:0 7px}
  .node span{gap:4px}
  .node small{font-size:13px}
  .node span svg{width:16px;height:16px}
}
@media(prefers-reduced-motion:reduce){.pulse{animation:none}.diagram circle{display:none}}
</style>
