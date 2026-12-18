<template>
  <el-dialog :model-value="true" :title="'异常重排 · ' + planNo" width="min(1120px, 95vw)" top="5vh"
    append-to-body :close-on-click-modal="false" :show-close="!saving" :close-on-press-escape="!saving"
    @close="emit('close')">
    <div v-loading="opening" class="replan">
      <el-radio-group v-model="form.type" :disabled="saving">
        <el-radio-button value="SHORTAGE">缺料</el-radio-button>
        <el-radio-button value="EQUIPMENT">设备故障</el-radio-button>
        <el-radio-button value="URGENT">紧急插单</el-radio-button>
      </el-radio-group>
      <el-form label-position="top" :disabled="saving" class="replan-fields">
        <el-form-item label="异常生效日"><el-date-picker v-model="form.effectiveDate" type="date" value-format="YYYY-MM-DD" /></el-form-item>
        <el-form-item v-if="form.type==='SHORTAGE'" label="缺料物料">
          <el-select v-model="form.materialId" filterable><el-option v-for="m in options.materials" :key="m.id" :value="m.id" :label="m.code+' · '+m.name" /></el-select>
        </el-form-item>
        <el-form-item v-if="form.type==='SHORTAGE'" :label="'情景可用量上限' + (material ? '（'+material.unit+'）' : '')">
          <el-input-number v-model="form.availableLimit" :min="0" :max="material ? Number(material.available) : undefined" :controls="false" placeholder="留空使用主库可用量" />
          <small v-if="material">主库可用 {{ material.available }} {{ material.unit }}</small>
        </el-form-item>
        <el-form-item v-if="form.type==='EQUIPMENT'" label="故障设备">
          <el-select v-model="form.equipmentCode" filterable><el-option v-for="m in options.machines" :key="m.code" :value="m.code" :label="m.code+' · '+m.name+'（'+(machineStatus[m.status] || m.status)+'）'" /></el-select>
        </el-form-item>
        <el-form-item v-if="form.type!=='URGENT'" :label="form.type==='SHORTAGE'?'预计足量到料日':'预计设备恢复日'">
          <el-date-picker v-model="form.recoveryDate" type="date" value-format="YYYY-MM-DD" placeholder="未知可留空" />
        </el-form-item>
        <el-form-item v-else label="待插入的已审核订单行">
          <el-select v-model="form.urgentLineId" filterable placeholder="选择还有未排数量的订单行">
            <el-option v-for="l in options.urgentLines" :key="l.id" :value="l.id" :label="l.orderNo+' · 行 '+l.id+' · '+l.product+'（待排 '+l.remaining+'）'" />
          </el-select>
        </el-form-item>
      </el-form>
      <p class="replan-note">{{ notes[form.type] }}</p>
      <el-button type="primary" plain :loading="loading" :disabled="!canPreview || saving" @click="preview">预览受影响订单</el-button>
      <el-alert v-if="error" :title="error" type="warning" :closable="false" show-icon />
      <template v-if="result">
        <p v-if="!result.orders.length && !result.blockers.length">当前条件下没有需要调整的订单。</p>
        <template v-if="result.orders.length">
          <h3>订单交期变化</h3>
          <p class="replan-note">预计可交日按各未交订单行最后一批排产齐套计算，未计物流运输。展开可核对客户要求日期、未排数量和每行延期天数。</p>
          <el-table :data="result.orders" row-key="orderNo" border size="small" default-expand-all>
            <el-table-column type="expand" width="36"><template #default="{ row }">
              <el-table :data="row.lines" size="small">
                <el-table-column prop="lineId" label="订单行 ID" width="100" />
                <el-table-column prop="product" label="产品" min-width="145" />
                <el-table-column label="客户要求交期" min-width="112"><template #default="{row:l}">{{ l.due || '未登记' }}</template></el-table-column>
                <el-table-column label="原预计可交" min-width="112"><template #default="{row:l}">{{ l.oldReady || '待定' }}</template></el-table-column>
                <el-table-column label="重排后预计可交" min-width="126"><template #default="{row:l}">{{ l.newReady || '待定' }}</template></el-table-column>
                <el-table-column prop="uncovered" label="仍未排数量" width="94" />
                <el-table-column label="较要求交期" width="110"><template #default="{row:l}">{{ l.lateDays == null ? '待定' : l.lateDays ? '晚 '+l.lateDays+' 天' : '可按期' }}</template></el-table-column>
              </el-table>
            </template></el-table-column>
            <el-table-column prop="orderNo" label="受影响订单" min-width="170" />
            <el-table-column label="原整单预计可交"><template #default="{row}">{{ row.oldReady || '待定' }}</template></el-table-column>
            <el-table-column label="重排后整单预计可交"><template #default="{row}">{{ row.newReady || '待定' }}</template></el-table-column>
          </el-table>
        </template>
        <p v-if="result.insertion">拟新增紧急草稿：{{ result.insertion.orderNo }} 行 {{ result.insertion.lineId }}，数量 {{ result.insertion.quantity }}，计划 {{ result.insertion.start || '待定' }} 至 {{ result.insertion.end || '待定' }}。</p>
        <el-table v-if="result.plans.length" :data="result.plans" size="small" border>
          <el-table-column prop="planNo" label="调整计划" min-width="135" />
          <el-table-column prop="version" label="当前版本" width="80" />
          <el-table-column prop="cause" label="影响原因" min-width="175" />
          <el-table-column prop="oldEnd" label="原计划结束" width="115" />
          <el-table-column label="新计划结束" width="115"><template #default="{row}">{{ row.newEnd || '待定' }}</template></el-table-column>
        </el-table>
        <el-alert v-for="b in result.blockers" :key="b" :title="b" type="warning" :closable="false" />
        <el-form-item v-if="result.canConfirm" label="调整原因（必填）">
          <el-input v-model="reason" type="textarea" :rows="2" maxlength="500" show-word-limit :disabled="saving" placeholder="说明到料、维修安排或插单依据，确认后随计划版本保存" />
        </el-form-item>
      </template>
    </div>
    <template #footer>
      <el-button :disabled="saving" @click="emit('close')">关闭</el-button>
      <el-button type="primary" :disabled="!result?.canConfirm || !reason.trim() || loading" :loading="saving" @click="confirm">确认重排</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { planRescheduleOptions, previewPlanReschedule, confirmPlanReschedule } from '@/modules/planning/planner'

const props = defineProps({ planNo: { type: String, required: true } })
const emit = defineEmits(['close', 'confirmed'])
const options = reactive({ materials: [], machines: [], urgentLines: [] })
const form = reactive({ type: 'SHORTAGE', effectiveDate: '', recoveryDate: '', materialId: null, availableLimit: undefined, equipmentCode: '', urgentLineId: null })
const opening = ref(true), loading = ref(false), saving = ref(false), error = ref(''), reason = ref(''), result = ref(null)
let revision = 0
const notes = {
  SHORTAGE: '按未下发计划的开工顺序分配主库可用库存，使用有效 BOM 计算缺口。到料日是计划员输入的足量到料预计日。',
  EQUIPMENT: '按所选设备的实际工序时段计算停用影响，从恢复日零时起重新可用。已有工单的占用固定。',
  URGENT: '从生效日起给订单行的未排数量优先排工序。沿用每台每日 16 标准工时，避让已下发工单。确认后生成紧急计划草稿。'
}
const material = computed(() => options.materials.find(m => m.id === form.materialId))
const machineStatus = { IDLE: '空闲', RUNNING: '运行中', FAULT: '故障', MAINTAINING: '维护中', SCRAPPED: '已报废' }
const canPreview = computed(() => !opening.value && form.effectiveDate &&
  (form.type === 'SHORTAGE' ? form.materialId : form.type === 'EQUIPMENT' ? form.equipmentCode : form.urgentLineId))

function scenario() {
  const base = { type: form.type, effectiveDate: form.effectiveDate }
  if (form.type === 'URGENT') return { ...base, urgentLineId: form.urgentLineId }
  base.recoveryDate = form.recoveryDate || null
  return form.type === 'EQUIPMENT' ? { ...base, equipmentCode: form.equipmentCode }
    : { ...base, materialId: form.materialId, availableLimit: form.availableLimit ?? null }
}
watch(form, () => { revision++; result.value = null; error.value = ''; loading.value = false }, { flush: 'sync' })
watch(() => form.materialId, () => { form.availableLimit = undefined }, { flush: 'sync' })
onBeforeUnmount(() => { revision++ })
onMounted(async () => {
  try {
    const data = await planRescheduleOptions(props.planNo)
    Object.assign(options, data)
    form.effectiveDate = data.today
    form.equipmentCode = data.planMachines[0] || data.machines[0]?.code || ''
    form.materialId = data.planMaterials.find(id => data.materials.some(m => m.id === id)) ?? data.materials[0]?.id ?? null
  } catch (e) { error.value = e.message } finally { opening.value = false }
})
async function preview() {
  if (loading.value || saving.value || !canPreview.value) return
  const turn = ++revision
  loading.value = true; result.value = null; error.value = ''
  try {
    const value = await previewPlanReschedule(props.planNo, scenario())
    if (turn === revision) result.value = value
  } catch (e) { if (turn === revision) error.value = e.message }
  finally { if (turn === revision) loading.value = false }
}
async function confirm() {
  if (saving.value || !result.value?.canConfirm || !reason.value.trim()) return
  saving.value = true; error.value = ''
  try {
    const saved = await confirmPlanReschedule(props.planNo, {
      scenario: scenario(), reviewVersion: result.value.reviewVersion, reason: reason.value.trim()
    })
    ElMessage.success('已确认重排，调整 ' + saved.updatedPlans + ' 份已有计划' + (saved.insertedPlanNo ? '，新增 ' + saved.insertedPlanNo : ''))
    emit('confirmed')
  } catch (e) { result.value = null; error.value = e.message }
  finally { saving.value = false }
}
</script>

<style scoped>
.replan { display: grid; gap: 14px; }
.replan-fields { display: grid; grid-template-columns: repeat(auto-fit, minmax(180px, 1fr)); gap: 12px; }
.replan-fields :deep(.el-form-item) { margin: 0; }
.replan-fields :deep(.el-date-editor), .replan-fields :deep(.el-input-number) { width: 100%; }
.replan-fields small, .replan-note { color: var(--el-text-color-secondary); font-size: 13px; }
.replan h3, .replan p { margin: 0; }
.replan > .el-button { justify-self: start; }
</style>
