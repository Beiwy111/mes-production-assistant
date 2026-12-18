<template>
  <section class="work-time" v-loading="loading" aria-label="生产停复工记录">
    <header><strong>停复工与工时</strong><el-button size="small" :disabled="saving" @click="load">刷新记录</el-button></header>
    <el-alert v-if="error" :title="error" type="warning" :closable="false" show-icon />
    <p v-if="data && !data.available">当前数据库尚未启用生产停复工记录。</p>
    <template v-if="data?.available">
      <div class="work-time__stats">
        <el-tag :type="data.paused ? 'warning' : 'info'">{{ data.paused ? '停工中' : '无未恢复停工' }}</el-tag>
        <span>本工序已报 <b>{{ data.stageReported }} / {{ data.assigned }}</b> 台</span>
        <span>工单齐套完成 <b>{{ data.finishedGoods ?? '待核对' }}</b> 台</span>
        <span>已报有效工时 <b>{{ duration(data.productiveSeconds) }}</b></span>
        <span>累计停工 <b>{{ duration(data.stoppedSeconds) }}</b></span>
      </div>
      <p v-if="data.legacyReports">其中 {{ data.legacyReports }} 笔历史报工沿用原登记工时。</p>
      <el-alert v-if="!data.quantitiesMatch" type="warning" :closable="false" :title="'派工累计登记 '+data.stageRecorded+' 台，有效报工合计 '+data.stageReported+' 台。请主管核对后继续报工。'" />
      <p v-if="data.paused">停工原因：{{ causes[data.openStop.category] }} · {{ data.openStop.reason }}。登记于 {{ format(data.openStop.at) }}。</p>
      <p v-if="data.blockedByEquipment">当前设备仍有故障或未关闭设备报警，处理后可刷新并复工。</p>
      <div v-if="!readOnly && data.canOperate" class="work-time__actions">
        <el-select v-if="!data.paused" v-model="category" aria-label="停工类别" :teleported="false" style="width:128px">
          <el-option v-for="(label,key) in causes" :key="key" :value="key" :label="label" />
        </el-select>
        <el-input v-model="reason" :placeholder="data.paused?'填写恢复条件或处理结果':'填写停工原因'" maxlength="500" :disabled="saving" />
        <el-button :type="data.paused?'success':'warning'" :loading="saving" :disabled="!reason.trim() || data.blockedByEquipment || loading" @click="submit">
          {{ data.paused ? '确认复工' : '上报并停工' }}
        </el-button>
      </div>
      <details v-if="data.history.length || data.reports.length">
        <summary>查看停复工和报工明细</summary>
        <el-table v-if="data.history.length" :data="data.history" size="small" border>
          <el-table-column label="时间" width="162"><template #default="{row}">{{ format(row.at) }}</template></el-table-column>
          <el-table-column label="操作" width="68"><template #default="{row}">{{ kinds[row.kind] }}</template></el-table-column>
          <el-table-column prop="actor" label="操作人" min-width="103" />
          <el-table-column prop="equipment" label="设备" min-width="110" />
          <el-table-column label="原因 / 报警" min-width="210"><template #default="{row}">
            {{ [causes[row.category],row.reason].filter(Boolean).join(' · ') }}
            <small v-if="row.alarm">{{ row.alarm }} · {{ alarmStates[row.alarmStatus] || '记录待核对' }}</small>
          </template></el-table-column>
        </el-table>
        <el-table v-if="data.reports.length" :data="data.reports" size="small" border>
          <el-table-column prop="no" label="报工单" min-width="145" /><el-table-column prop="actor" label="报工人" />
          <el-table-column label="登记时段" min-width="155"><template #default="{row}">{{ format(row.start) }}<small>{{ format(row.end) }}</small></template></el-table-column>
          <el-table-column prop="quantity" label="数量（台）" width="88" />
          <el-table-column label="有效工时" min-width="98"><template #default="{row}">{{ row.productiveSeconds == null ? row.hours+' 小时（原记录）' : duration(row.productiveSeconds) }}</template></el-table-column>
          <el-table-column label="状态" width="80"><template #default="{row}">{{ reportStates[row.status] || row.status }}</template></el-table-column>
        </el-table>
      </details>
    </template>
  </section>
</template>

<script setup>
import { onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { postMesAction } from '@/api/mes'
const props=defineProps({ dispatchNo:{type:String,required:true}, readOnly:Boolean, revision:[String,Number] })
const emit=defineEmits(['loaded','changed'])
const causes={MATERIAL:'缺料',EQUIPMENT:'设备故障',QUALITY:'质量异常',PROCESS:'工艺异常',SAFETY:'安全异常'}
const kinds={START:'开工',STOP:'停工',RESUME:'复工'}
const alarmStates={OPEN:'待处理',RECEIVED:'已接收',PROCESSING:'处理中',CLOSED:'已关闭',CANCELLED:'已取消'}
const reportStates={SUBMITTED:'已提交',CONFIRMED:'已确认',REJECTED:'已驳回'}
const format=t=>t ? t.replace('T',' ').slice(0,19) : '未记录'
function duration(n) {
  const minutes=Math.floor(n/60), seconds=n%60
  return seconds ? minutes+' 分 '+seconds+' 秒' : minutes+' 分钟'
}
const data=ref(null), error=ref(''), loading=ref(false), saving=ref(false), category=ref('MATERIAL'), reason=ref('')
let seq=0, pending=null
async function load() {
  const ticket=++seq, dispatchId=props.dispatchNo
  loading.value=true; error.value=''
  try {
    const res=await postMesAction({action:'productionTimeDetail',payload:{dispatchId}},{silent:true})
    if(ticket===seq){data.value=res;emit('loaded',res)}
  } catch(e) {
    if(ticket===seq){data.value=null;error.value=e.message;emit('loaded',null)}
  } finally { if(ticket===seq)loading.value=false }
}
async function submit() {
  if(saving.value || !data.value?.canOperate || loading.value || !reason.value.trim())return
  const dispatchId=props.dispatchNo, action=data.value.paused?'resumeProduction':'stopProduction'
  const body={dispatchId,version:data.value.version,reason:reason.value.trim()}
  if(action==='stopProduction')body.category=category.value
  const signature=JSON.stringify([action,body])
  if(pending?.signature!==signature)pending={signature,key:globalThis.crypto?.randomUUID?.() || String(Date.now())+'-'+Math.random().toString(36).slice(2)}
  saving.value=true
  try {
    await postMesAction({action,payload:{...body,requestId:pending.key}},{silent:true})
    if(dispatchId!==props.dispatchNo)return
    pending=null; reason.value=''; ElMessage.success(action==='stopProduction'?'已登记停工并上报安灯':'已登记复工')
    emit('changed')
    await load()
  } catch(e) {
    if(dispatchId===props.dispatchNo){await load();error.value=e.message}
  } finally {saving.value=false}
}
watch(()=>[props.dispatchNo,props.revision],([id],old)=>{
  if(id!==old?.[0]){data.value=null;reason.value='';pending=null}
  load()
},{immediate:true})
onBeforeUnmount(()=>{seq++})
</script>

<style scoped>
.work-time {display:grid;gap:12px;border:1px solid var(--el-border-color-light);border-radius:8px;padding:14px;margin:10px 0 16px}
.work-time header,.work-time__stats,.work-time__actions {display:flex;align-items:center;gap:12px;flex-wrap:wrap}
.work-time header {justify-content:space-between}
.work-time__stats {color:var(--el-text-color-regular);font-size:14px}
.work-time__actions .el-input {flex:1 1 200px}
.work-time p,.work-time small {margin:0;color:var(--el-text-color-secondary);font-size:13px}
.work-time small {display:block}
.work-time summary {cursor:pointer;color:var(--el-color-primary)}
.work-time .el-table {margin-top:8px}
</style>
