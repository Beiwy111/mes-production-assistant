<template>
  <el-dialog :model-value="true" :title="selectedNo ? '派工联查 · '+selectedNo : '主管派工异常联查'"
    width="min(1140px, 96vw)" top="4vh" append-to-body :close-on-click-modal="false"
    :show-close="!saving" :close-on-press-escape="!saving" @close="emit('close')">
    <div class="dx" v-loading="loading">
      <div class="dx-tools">
        <el-button v-if="selectedNo" :disabled="saving" @click="openList">返回异常列表</el-button>
        <template v-else>
          <el-select v-model="filter" :teleported="false" aria-label="异常类型" style="width:165px">
            <el-option value="" label="全部异常" /><el-option v-for="(v,k) in labels" :key="k" :value="k" :label="v" />
          </el-select>
          <el-input v-model="keyword" clearable placeholder="派工单、工单、操作员或设备" style="max-width:280px" />
        </template>
        <el-button :disabled="saving" @click="reload">刷新</el-button>
      </div>
      <el-alert v-if="error" :title="error" type="warning" show-icon :closable="false" />
      <template v-if="!selectedNo && list">
        <p class="dx-note">同一操作员或设备有 {{ list.backlogThreshold }} 张及以上待接派工计入积压。下发满 {{ list.timeoutMinutes }} 分钟仍未接单计入超时。数据核对时间 {{ formatTime(list.checkedAt) }}。</p>
        <el-table :data="filtered" stripe border size="small" max-height="460" empty-text="当前条件下没有异常派工">
          <el-table-column label="派工单 / 工单" min-width="164"><template #default="{row}"><b>{{ row.task.dispatchNo }}</b><small>{{ row.task.workOrderNo }}</small></template></el-table-column>
          <el-table-column label="工序 / 操作员" min-width="115"><template #default="{row}">{{ row.task.step }}<small>{{ row.task.operatorName || row.task.username || '未绑定' }}</small></template></el-table-column>
          <el-table-column label="设备" min-width="125"><template #default="{row}">{{ row.task.equipmentName || '未绑定' }}<small>{{ row.task.equipmentCode }}</small></template></el-table-column>
          <el-table-column label="异常依据" min-width="232"><template #default="{row}">
            <div v-for="issue in row.issues" :key="issue.code"><strong>{{ labels[issue.code] }}</strong> · {{ issue.description }}</div>
          </template></el-table-column>
          <el-table-column label="已报 / 剩余" width="105"><template #default="{row}">{{ row.task.reported }} / {{ row.quantitiesMatch ? row.remaining : '待核对' }}</template></el-table-column>
          <el-table-column width="72"><template #default="{row}"><el-button link type="primary" @click="openDetail(row.task.dispatchNo)">联查</el-button></template></el-table-column>
        </el-table>
      </template>
      <template v-if="selectedNo && detail">
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="工单">{{ task.workOrderNo }}</el-descriptions-item>
          <el-descriptions-item label="计划">{{ task.planNo || '未关联' }}</el-descriptions-item>
          <el-descriptions-item label="工序">{{ task.step }}</el-descriptions-item>
          <el-descriptions-item label="当前操作员">{{ task.operatorName || '未绑定' }} {{ task.username }}</el-descriptions-item>
          <el-descriptions-item label="当前设备">{{ task.equipmentName || '未绑定' }} {{ task.equipmentCode }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ state(task.status) }}</el-descriptions-item>
          <el-descriptions-item label="派工数量">{{ task.assigned }}</el-descriptions-item>
          <el-descriptions-item label="有效报工">{{ task.reported }}</el-descriptions-item>
          <el-descriptions-item label="剩余数量">{{ detail.row.quantitiesMatch ? detail.row.remaining : '待核对' }}</el-descriptions-item>
        </el-descriptions>
        <p v-if="detail.row.waitedMinutes != null" class="dx-note">下发于 {{ formatTime(task.assignedAt) }}，已等待 {{ detail.row.waitedMinutes }} 分钟。</p>
        <div v-for="issue in detail.row.issues" :key="issue.code"><el-tag :type="issue.code==='EQUIPMENT'?'danger':'warning'">{{ labels[issue.code] }}</el-tag> {{ issue.description }}</div>
        <p v-for="a in detail.row.alarms" :key="a.no" class="dx-note">{{ a.no }} · {{ a.description }}（{{ alarmState(a.status) }}）</p>
        <el-alert v-if="!detail.row.quantitiesMatch" type="warning" :closable="false" :title="'派工累计 '+task.recorded+'，有效报工合计 '+task.reported+'。请先核对原始报工，当前无法调整。'" />
        <p v-if="!detail.row.issues.length" class="dx-note">当前没有待处置异常，可查看历史记录。</p>
        <template v-if="detail.canRemind || detail.canAdjust">
          <el-radio-group v-model="mode" :disabled="saving">
            <el-radio-button value="remind" :disabled="!detail.canRemind">催办</el-radio-button>
            <el-radio-button value="adjust" :disabled="!detail.canAdjust">调整安排</el-radio-button>
          </el-radio-group>
          <template v-if="mode==='adjust'">
            <div class="dx-tools">
              <el-select v-model="workerId" filterable :teleported="false" aria-label="目标操作员" placeholder="选择目标操作员" :disabled="saving" style="width:240px" @change="machineId=null">
                <el-option v-for="c in detail.choices" :key="c.worker.id" :value="c.worker.id" :label="c.worker.name+' · '+c.worker.username" />
              </el-select>
              <el-select v-model="machineId" filterable :teleported="false" aria-label="目标设备" placeholder="选择目标设备" :disabled="saving || !workerId" style="width:260px">
                <el-option v-for="m in machines" :key="m.id" :value="m.id" :label="m.name+' · '+m.code" />
              </el-select>
            </div>
            <p class="dx-note">{{ detail.choices.length ? '换人后由新操作员接单。原操作员仅换设备时，已开工的任务回到已接收，需核对设备后再开工。历史报工保留。' : '当前没有岗位、车间匹配且可调入的人员和设备组合。' }}</p>
          </template>
          <p v-else class="dx-note">催办将发给当前派工接收人 {{ task.username }}。</p>
          <el-input v-model="reason" type="textarea" :rows="2" maxlength="500" show-word-limit :disabled="saving"
            :placeholder="mode==='adjust'?'填写调整原因，确认后随派工记录保存':'填写催办原因，接收人可在派工通知中查看'" />
          <el-button class="dx-action" type="primary" :loading="saving"
            :disabled="!reason.trim() || (mode==='adjust' && (!workerId || !machineId)) || loading || !reviewed"
            @click="submit">{{ mode==='adjust' ? '确认调整' : '确认催办' }}</el-button>
        </template>
        <h4>报工明细</h4>
        <el-table :data="detail.reports" size="small" border max-height="190" empty-text="尚无报工记录">
          <el-table-column prop="no" label="报工单" min-width="160" /><el-table-column prop="operator" label="报工操作员" />
          <el-table-column prop="equipment" label="报工设备" /><el-table-column prop="quantity" label="数量" width="75" />
          <el-table-column label="状态" width="95"><template #default="{row}">{{ reportState(row.status) }}</template></el-table-column>
        </el-table>
        <h4>处置记录</h4>
        <el-table :data="detail.history" size="small" border max-height="225" empty-text="尚无主管处置记录">
          <el-table-column label="时间" width="158"><template #default="{row}">{{ formatTime(row.at) }}</template></el-table-column>
          <el-table-column label="操作" width="60"><template #default="{row}">{{ row.action==='DISPATCH_ADJUST'?'调整':'催办' }}</template></el-table-column>
          <el-table-column prop="facts.actor" label="操作账号" width="115" />
          <el-table-column prop="facts.reason" label="原因" min-width="145" />
          <el-table-column label="接收人 / 设备" min-width="190"><template #default="{row}">
            {{ row.facts.fromOperator }} → {{ row.facts.toOperator }}<small>{{ row.facts.fromEquipment }} → {{ row.facts.toEquipment }}</small>
          </template></el-table-column>
        </el-table>
      </template>
    </div>
  </el-dialog>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getDispatchExceptions, getDispatchException, remindDispatchException, adjustDispatchException } from '@/modules/dispatch/dispatchExceptions'

const props = defineProps({ initialNo: { type: String, default: '' } })
const emit = defineEmits(['close','changed'])
const labels = { BACKLOG: '任务积压', OVERDUE: '超时未接单', EQUIPMENT: '设备故障/停用' }
const state = value => ({ ASSIGNED:'待接单', ACCEPTED:'已接收', PRODUCING:'生产中', RUNNING:'生产中', COMPLETED:'已完成', QC_PENDING:'待质检', CANCELLED:'已取消' }[value] || value)
const alarmState = value => ({ OPEN:'待处理', RECEIVED:'已接收', PROCESSING:'处理中' }[value] || value)
const reportState = value => ({ SUBMITTED:'已提交', CONFIRMED:'已确认', REJECTED:'已驳回' }[value] || value)
const formatTime = value => value ? String(value).replace('T',' ').slice(0,19) : '未记录'
const selectedNo = ref(props.initialNo), list = ref(null), detail = ref(null), filter = ref(''), keyword = ref('')
const mode = ref('remind'), reason = ref(''), workerId = ref(null), machineId = ref(null)
const loading = ref(false), saving = ref(false), error = ref(''), reviewed = ref(false)
let sequence = 0
const task = computed(() => detail.value?.row.task)
const machines = computed(() => detail.value?.choices.find(c => c.worker.id===workerId.value)?.machines || [])
const filtered = computed(() => (list.value?.rows || []).filter(r => {
  const t = r.task, q = keyword.value.trim().toLowerCase()
  return (!filter.value || r.issues.some(i => i.code===filter.value)) &&
    (!q || [t.dispatchNo,t.workOrderNo,t.username,t.operatorName,t.equipmentCode,t.equipmentName].some(x => x?.toLowerCase().includes(q)))
}))
async function reload() {
  const id = ++sequence, no = selectedNo.value
  loading.value = true; reviewed.value = false; error.value = ''
  workerId.value = null; machineId.value = null
  try {
    if (no) {
      const response = await getDispatchException(no)
      if (id !== sequence) return
      detail.value = response; mode.value = response.canRemind ? 'remind' : 'adjust'; reviewed.value = true
    } else {
      const response = await getDispatchExceptions()
      if (id === sequence) list.value = response
    }
  } catch (e) { if (id === sequence) error.value = e.message }
  finally { if (id === sequence) loading.value = false }
}
function openList() { selectedNo.value=''; detail.value=null; reason.value=''; reload() }
function openDetail(no) { selectedNo.value=no; detail.value=null; reason.value=''; reload() }
async function submit() {
  if (saving.value || !reviewed.value || !reason.value.trim()) return
  saving.value = true
  try {
    const payload = { version:detail.value.row.version, reason:reason.value.trim() }
    const adjusted = mode.value === 'adjust'
    const receipt = adjusted
      ? await adjustDispatchException(selectedNo.value, { ...payload,targetOperatorId:workerId.value,targetEquipmentId:machineId.value })
      : await remindDispatchException(selectedNo.value,payload)
    reason.value=''
    ElMessage.success(adjusted ? '已调整，接收人 '+receipt.recipient+'，剩余 '+receipt.remaining : '已催办 '+receipt.recipient)
    emit('changed')
    await reload()
  } catch (e) {
    await reload()
    error.value = [e.message,error.value].filter(Boolean).join('。')
  } finally { saving.value=false }
}
onMounted(reload)
onBeforeUnmount(() => { sequence++ })
</script>

<style scoped>
.dx { display:grid; gap:12px }
.dx h4,.dx p { margin:0 }
.dx-tools { display:flex; align-items:center; flex-wrap:wrap; gap:10px }
.dx-action { justify-self:start }
.dx-note,.dx small { color:var(--el-text-color-secondary); font-size:13px }
.dx small { display:block }
</style>
