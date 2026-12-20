<script setup>
import {clockText,stateName,excerpt} from './liveAgentTrace'
import {experts} from './deploymentMap'
import {ExternalLink,Radio,RefreshCw} from 'lucide-vue-next'
defineProps({run:Object,trace:Object,runs:Array,at:Number,error:Boolean,pinned:String,header:Boolean})
defineEmits(['pin','select','retry'])
function openAssistant(){window.open('/assistant','_blank')}
</script>
<template>
 <div v-if="header" class="controls">
  <span class="state" :class="{failed:error}"><Radio/>{{error?'连接中断':!at?'正在连接':trace.phase}}</span>
  <button v-if="error" type="button" @click="$emit('retry')"><RefreshCw/>重连</button>
  <select v-else-if="runs.length" :value="pinned" aria-label="实时运行" @change="$emit('pin',$event.target.value)">
   <option value="">跟随最新 · {{runs[0].runId.slice(0,8)}}</option>
   <option v-for="r in runs" :key="r.runId" :value="r.runId">{{clockText(r.createdAt)}} · {{r.runId.slice(0,8)}} · {{stateName(r.status)}}</option>
  </select>
  <small v-if="at">当前账号 · {{clockText(at)}}</small>
  <button type="button" class="ask" @click="openAssistant">打开生产协作助手<ExternalLink/></button>
 </div>
 <div v-else class="trace" aria-live="polite">
  <div v-if="error" class="muted">无法读取助手网关，实时连线已停止。</div>
  <div v-else-if="!run" class="muted">{{at?'等待当前账号的协作请求 · 在新窗口提问后自动跟踪':'正在读取助手网关…'}}</div>
  <div v-else-if="run.invalidated" class="muted">本次证据已失效，已隐藏调用详情和结果。</div>
  <template v-else>
   <div class="summary">
    <strong>调用顺序</strong><span :title="run.runId">{{clockText(run.createdAt)}} · {{run.runId.slice(0,8)}}</span>
    <span v-if="run.truncated">仅显示网关保留的事件</span>
    <span v-if="run.finishedAt">{{run.finishedAt-run.createdAt}} ms</span>
    <span v-if="!trace.calls.length">{{run.status==='RUNNING'?'等待专家启动事件':'未记录专家调用'}}</span>
   </div>
   <div v-if="trace.calls.length" class="receipts">
    <button v-for="c in trace.calls" :key="c.id" type="button" class="receipt" :data-task="c.role"
      :class="c.status" @click="$emit('select',c.role)">
     <span class="headline"><strong>{{c.no?'#'+c.no:''}} {{c.name}}</strong><em>{{c.text}}</em></span>
     <span class="meta">{{clockText(c.at)}} {{c.elapsed?' · '+c.elapsed:''}} {{c.finishOrder&&trace.calls.length>1?' · 第 '+c.finishOrder+' 个结束':''}} {{c.upstream?.length?' · 接收'+c.upstream.map(id=>experts[id]).join('、')+'证据':''}}</span>
     <span class="result">{{excerpt(c.result)||'暂无结果摘要'}}</span>
    </button>
   </div>
   <div v-if="run.reply" class="reply"><strong>总协调结果</strong>{{excerpt(run.reply)}}</div>
  </template>
 </div>
</template>
<style scoped>
.controls,.controls button,.state,.summary,.headline{display:flex;align-items:center;gap:8px}
.controls{flex:1;flex-wrap:wrap;gap:12px;color:#475e80}
.controls button{cursor:pointer;font:inherit;font-size:13px;color:#2058bb;border:1px solid #ccdcf4;background:white;padding:7px 11px;border-radius:6px}
.controls svg{width:16px;height:16px}
.controls .ask{margin-left:auto}
.state{color:#007c69;font-weight:600}
.state.failed{color:#b33d32}
.trace{padding:14px 18px;border-top:1px solid #e1e7f2;font-size:14px;color:#193250;background:#fff}
.summary{gap:15px;flex-wrap:wrap}
.muted,.summary span,.meta{font-size:13px;color:#526784}
.receipts{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(275px,100%),1fr));gap:10px;margin-top:10px}
.receipt{display:grid;gap:4px;align-content:start;font:inherit;color:inherit;text-align:left;border-radius:7px;border:1px solid #d4e1f4;background:#f7faff;padding:10px 13px;cursor:pointer}
.headline{justify-content:space-between}
em{font-style:normal;color:#9c4931;font-size:13px}
.COMPLETED em{color:#00735d}
.RUNNING em{color:#265ee3}
.RUNNING{border-color:#7ca3fc;background:#f1f6ff}
.receipt:hover{border-color:#517ee6}
.result,.reply{overflow-wrap:anywhere;line-height:1.6}
.result{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:3;overflow:hidden}
.reply{margin-top:12px;max-height:125px;overflow:auto;white-space:pre-line}
.reply strong{color:#17479a;margin-right:12px}
</style>
