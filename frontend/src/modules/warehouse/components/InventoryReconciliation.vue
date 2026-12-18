<template>
  <section class="reconciliation">
    <el-form inline @submit.prevent="search(1)">
      <el-form-item label="物料"><el-select v-model="filter.materialId" clearable filterable placeholder="选择物料" style="width:215px">
        <el-option v-for="m in options.materials" :key="m.id" :value="m.id" :label="m.code + ' · ' + m.name" />
      </el-select></el-form-item>
      <el-form-item label="仓库"><el-select v-model="filter.warehouseCode" clearable placeholder="全部仓库" style="width:135px">
        <el-option v-for="w in warehouses" :key="w" :label="w" :value="w" />
      </el-select></el-form-item>
      <el-form-item label="库位"><el-input v-model.trim="filter.locationCode" clearable placeholder="完整库位号" /></el-form-item>
      <el-form-item label="批次"><el-input v-model.trim="filter.batchNo" clearable placeholder="完整批次号" /></el-form-item>
      <el-form-item><el-checkbox v-model="filter.exceptionsOnly">仅显示差异或待核</el-checkbox></el-form-item>
      <el-form-item><el-button type="primary" native-type="submit">查询库存</el-button></el-form-item>
      <el-form-item><el-button :disabled="!filter.materialId" @click="showPlans(filter.materialId)">查看缺料影响</el-button></el-form-item>
      <el-form-item><el-button :disabled="!newScopeReady" @click="openDetail(filter)">核对指定库位实物</el-button></el-form-item>
    </el-form>
    <el-alert v-if="listError" type="error" :title="listError" :closable="false" />
    <el-table :data="list.rows" v-loading="busy" border stripe>
      <el-table-column label="物料" min-width="170"><template #default="{row}">{{ row.materialCode }} · {{ row.materialName }}</template></el-table-column>
      <el-table-column prop="warehouseCode" label="仓库" min-width="100" />
      <el-table-column label="库位 / 批次" min-width="195"><template #default="{row}">{{ row.locationCode || '未记录' }} / {{ row.batchNo || '未记录' }}</template></el-table-column>
      <el-table-column label="账面" min-width="96"><template #default="{row}">{{ amount(row.bookQuantity,row.unit) }}</template></el-table-column>
      <el-table-column label="上次实盘" min-width="98"><template #default="{row}">{{ amount(row.physical,row.unit,'未盘点') }}</template></el-table-column>
      <el-table-column label="盘点时差额" min-width="100"><template #default="{row}">{{ delta(row.countDifference,row.unit) }}</template></el-table-column>
      <el-table-column label="账与流水" min-width="135"><template #default="{row}"><el-tag :type="ledgerOk(row) ? 'success' : 'warning'">{{ ledgerLabel(row) }}</el-tag></template></el-table-column>
      <el-table-column label="操作" width="78"><template #default="{row}"><el-button link type="primary" @click="openDetail(row)">核对</el-button></template></el-table-column>
    </el-table>
    <el-pagination v-if="list.total > list.size" layout="prev, pager, next, total" :total="list.total" :page-size="list.size" :current-page="list.page" @current-change="search" />

    <el-dialog v-model="detailOpen" title="库存核对" width="min(1100px, 96vw)" append-to-body>
      <el-alert v-if="detailError" type="warning" :title="detailError" :closable="false" />
      <div v-loading="detailBusy" class="detail-body">
        <template v-if="detail">
          <h3>{{ row.materialCode }} · {{ row.materialName }}</h3>
          <p>{{ row.warehouseCode }} ／ {{ row.locationCode || '库位未记录' }} ／ {{ row.batchNo || '批次未记录' }}
            <el-button link type="primary" @click="showPlans(row.materialId)">查看此物料的缺料影响</el-button>
          </p>
          <el-descriptions border :column="3">
            <el-descriptions-item label="当前账面">{{ amount(row.bookQuantity,row.unit) }}</el-descriptions-item>
            <el-descriptions-item label="可用 / 预留">{{ amount(row.available,row.unit) }} / {{ amount(row.reserved,row.unit) }}</el-descriptions-item>
            <el-descriptions-item label="流水推算">{{ amount(row.expected,row.unit,'期初待核') }} · {{ ledgerLabel(row) }}</el-descriptions-item>
            <el-descriptions-item label="启用时账面">{{ amount(row.openingBook,row.unit,'期初待核') }}</el-descriptions-item>
            <el-descriptions-item label="启用后入库">{{ amount(row.incoming - row.openingIn,row.unit) }}</el-descriptions-item>
            <el-descriptions-item label="启用后出库">{{ amount(row.outgoing - row.openingOut,row.unit) }}</el-descriptions-item>
          </el-descriptions>
          <p class="hint">联查自 {{ options.startedAt }} 启用。此前的流水可追溯，余额从启用时的账面起算。</p>
          <el-alert v-if="row.unresolved" type="warning" :closable="false" :title="'有 ' + row.unresolved + ' 笔流水的归属或方向待核，已排除其数量。'" />
          <el-alert v-if="row.countId && movementAfterCount" type="info" :closable="false" title="上次盘点后流水已有变化。历史实盘数对应当时的账面。" />
          <h4>出入库流水</h4>
          <el-table :data="detail.flows" size="small" border empty-text="本批次、库位无流水">
            <el-table-column label="流水 / 时间" min-width="185"><template #default="{row:f}">{{ f.transactionNo }}<br>{{ f.handledAt }}</template></el-table-column>
            <el-table-column label="类型 / 数量" min-width="115"><template #default="{row:f}">{{ types[f.type] || f.type }}<br>{{ trusted(f) ? (f.direction > 0 ? '+' : '−') : '待核 ' }}{{ amount(f.quantity,row.unit) }}</template></el-table-column>
            <el-table-column label="来源单据" min-width="150"><template #default="{row:f}">{{ [f.purchaseOrderNo,f.workOrderNo,f.inspectionNo].filter(Boolean).join(' ／ ') || '未关联' }}</template></el-table-column>
            <el-table-column label="流水库位 / 批次" min-width="160"><template #default="{row:f}">{{ f.locationCode || '未记录' }} / {{ f.batchNo || '未记录' }}</template></el-table-column>
            <el-table-column label="经办 / 说明" min-width="170"><template #default="{row:f}">{{ f.actor || '未记录' }} · {{ f.remark || '无备注' }}<span v-if="!trusted(f)"> · 归属或方向待核</span></template></el-table-column>
          </el-table>
          <el-pagination v-if="detail.total > detail.size" layout="prev, pager, next" :total="detail.total" :page-size="detail.size" :current-page="detail.page" @current-change="page => readDetail(scope,page)" />
          <h4>登记实盘</h4>
          <el-form inline @submit.prevent="saveCount">
            <el-form-item label="实盘数量"><el-input v-model.trim="observation.quantity" inputmode="decimal" placeholder="输入实盘数量" style="width:152px"><template #suffix>{{ row.unit }}</template></el-input></el-form-item>
            <el-form-item label="原因"><el-select v-model="observation.reason" :teleported="false" style="width:138px">
              <el-option v-for="(label,key) in reasons" :key="key" :label="label" :value="key" />
            </el-select></el-form-item>
            <el-form-item label="关联流水"><el-input v-model.trim="observation.transactionNo" clearable placeholder="可选，填写流水号" /></el-form-item>
            <el-form-item label="现场说明"><el-input v-model.trim="observation.note" maxlength="500" placeholder="有差异时填写核对情况" /></el-form-item>
            <el-form-item><el-button type="primary" :loading="saving" :disabled="detailBusy || !detail.version" native-type="submit">登记实盘</el-button></el-form-item>
          </el-form>
          <p class="hint">登记保留盘点人、当时账面和现场说明。库存调整需另行办理。</p>
          <h4>最近盘点记录</h4>
          <el-table :data="detail.counts" size="small" border empty-text="尚无实盘记录">
            <el-table-column prop="countedAt" label="盘点时间" width="165" />
            <el-table-column label="当时账面 / 实盘 / 差额" min-width="168"><template #default="{row:c}">{{ amount(c.book) }} / {{ amount(c.physical) }} / {{ delta(c.physical-c.book,row.unit) }}</template></el-table-column>
            <el-table-column prop="actor" label="盘点人" min-width="110" />
            <el-table-column label="原因 / 现场说明" min-width="180"><template #default="{row:c}">{{ reasons[c.reason] }} · {{ c.note || '无备注' }}</template></el-table-column>
            <el-table-column prop="transactionNo" label="关联流水" min-width="130" />
          </el-table>
        </template>
      </div>
    </el-dialog>
    <el-dialog v-model="plansOpen" title="缺料影响的生产计划" width="min(1000px, 96vw)" append-to-body>
      <el-alert v-if="impactError" type="error" :closable="false" :title="impactError" />
      <div v-loading="impactBusy" class="detail-body" v-if="impact">
        <h3>{{ impact.material.code }} · {{ impact.material.name }}</h3>
        <p>当前可用 {{ amount(impact.available,impact.material.unit) }}，{{ impact.affectedPlans }} 个生产计划有预计缺口。</p>
        <p class="hint">按已登记的领料需求和有效 BOM 估算。可用库存先分给已下达工单，再分给已发布计划，草案及待审计划排在最后。同一顺位按用料日期分配。</p>
        <el-table :data="impact.rows" stripe border empty-text="当前未查到可归属的待用料需求">
          <el-table-column label="计划 / 工单" min-width="150"><template #default="{row:r}">{{ r.source.planNo || '未关联计划' }}<br>{{ r.source.workOrder || '未下达部分' }}</template></el-table-column>
          <el-table-column prop="source.needOn" label="计划用料日" min-width="107" />
          <el-table-column prop="source.basis" label="需求依据" min-width="170" />
          <el-table-column v-for="c in impactColumns" :key="c[0]" :label="c[1]" min-width="82"><template #default="{row:r}">{{ amount(c[0]==='need' ? r.source.need : r[c[0]]) }}</template></el-table-column>
        </el-table>
        <p v-for="n in impact.notes" :key="n" class="hint">{{ n }}</p>
      </div>
      <p v-else-if="impactBusy">正在核对计划用料…</p>
    </el-dialog>
  </section>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { reconciliationOptions, reconciliationList, reconciliationDetail, registerPhysicalCount, materialPlanImpact } from '@/modules/warehouse/api/warehouse'

const options = ref({ materials: [], slots: [] })
const filter = reactive({ materialId: null, warehouseCode: '', locationCode: '', batchNo: '', exceptionsOnly: false })
const list = ref({ rows: [], total: 0 }), busy = ref(false), listError = ref('')
const warehouses = computed(() => [...new Set(options.value.slots.map(s => s.warehouseCode))])
const newScopeReady = computed(() => filter.materialId && filter.warehouseCode && filter.locationCode && filter.batchNo)
const detailOpen = ref(false), detailBusy = ref(false), detailError = ref(''), detail = ref(null), scope = ref(null)
const row = computed(() => detail.value?.row)
const movementAfterCount = computed(() => ['ledgerTail','incoming','outgoing'].some((key,i) => Number(row.value[key]) !== Number(row.value[['countedTail','countedIn','countedOut'][i]])))
const emptyCount = () => ({quantity: '', reason: 'VERIFY', note: '', transactionNo: ''})
const observation = reactive(emptyCount()), saving = ref(false)
const plansOpen = ref(false), impactBusy = ref(false), impactError = ref(''), impact = ref(null)
const impactColumns = [['need','尚需'],['availableBefore','分配前可用'],['covered','可覆盖'],['shortage','缺口']]
const reasons = { VERIFY:'待核查', MATCH:'账实相符', UNPOSTED_IN:'入库待核', UNPOSTED_OUT:'出库待核', LOCATION:'库位差异', DAMAGE:'破损待核', OTHER:'其他' }
const types = { PURCHASE_IN:'采购入库', PRODUCT_IN:'成品入库', ADJUST_IN:'调整入库', ISOLATE_IN:'隔离入库', MATERIAL_OUT:'生产领料', SALE_OUT:'销售出库', ADJUST_OUT:'调整出库', ISOLATE_OUT:'隔离出库' }
const format = new Intl.NumberFormat('zh-CN',{maximumFractionDigits:4})
const amount = (n,unit='',missing='—') => n == null ? missing : format.format(n) + (unit ? ' ' + unit : '')
const delta = (n,unit) => n == null ? '—' : (n > 0 ? '+' : '') + amount(n,unit)
const trusted = f => ['INVENTORY','DIMENSIONS'].includes(f.basis) && Number(f.direction) !== 0
const ledgerOk = r => !Number(r.unresolved) && r.expected != null && Number(r.expected) === Number(r.bookQuantity)
const ledgerLabel = r => r.unresolved ? '流水归属待核' : r.expected == null ? '期初待核' : ledgerOk(r) ? '相符' : '差额 ' + delta(r.bookQuantity - r.expected,r.unit)
let searchSeq = 0, detailSeq = 0, planSeq = 0, lastSubmission = null
async function search(page=1) {
  const id = ++searchSeq
  busy.value = true; listError.value = ''
  try {
    const data = await reconciliationList({...filter,materialId:filter.materialId || null,page})
    if (id === searchSeq) list.value = data
  } catch (e) { if (id === searchSeq) { list.value = {rows:[],total:0}; listError.value = e.message } }
  finally { if (id === searchSeq) busy.value = false }
}
function openDetail({materialId,warehouseCode,locationCode,batchNo}) {
  scope.value = {materialId,warehouseCode,locationCode,batchNo}
  detail.value = null; detailError.value = ''; Object.assign(observation,emptyCount()); lastSubmission = null
  detailOpen.value = true
  readDetail(scope.value)
}
async function readDetail(key,page=1) {
  const id = ++detailSeq
  detailBusy.value = true
  try { const data = await reconciliationDetail(key,page); if (id === detailSeq) detail.value = data }
  catch (e) { if (id === detailSeq) { detail.value = null; detailError.value = e.message } }
  finally { if (id === detailSeq) detailBusy.value = false }
}
function uuid() {
  if (globalThis.crypto.randomUUID) return crypto.randomUUID()
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 15) | 64; bytes[8] = (bytes[8] & 63) | 128
  const h = Array.from(bytes,b => b.toString(16).padStart(2,'0')).join('')
  return [h.slice(0,8),h.slice(8,12),h.slice(12,16),h.slice(16,20),h.slice(20)].join('-')
}
async function saveCount() {
  if (saving.value || !detail.value || detailBusy.value) return
  if (!/^\d{1,14}(\.\d{1,4})?$/.test(observation.quantity)) return ElMessage.warning('请输入非负实盘数量，最多四位小数')
  if (Number(observation.quantity) !== Number(row.value.bookQuantity) && (!observation.note || observation.reason === 'MATCH')) return ElMessage.warning('请填写差异原因和现场说明')
  const body = {scope:scope.value,version:detail.value.version,...observation}
  const signature = JSON.stringify(body)
  if (lastSubmission?.signature !== signature) lastSubmission = {signature,id:uuid()}
  saving.value = true; detailError.value = ''
  try {
    await registerPhysicalCount({...body,requestId:lastSubmission.id})
    if (scope.value !== body.scope) return
    ElMessage.success('实盘已登记'); Object.assign(observation,emptyCount()); lastSubmission = null
    await Promise.all([readDetail(body.scope),search(list.value.page)])
  } catch (e) {
    if (scope.value !== body.scope) return
    detailError.value = e.message
    if (/已变化|正在变化|刷新/.test(e.message)) await readDetail(body.scope)
  } finally { saving.value = false }
}
async function showPlans(id) {
  const seq = ++planSeq
  impact.value = null; impactError.value = ''; plansOpen.value = true; impactBusy.value = true
  try { const data = await materialPlanImpact(id); if (seq === planSeq) impact.value = data }
  catch(e) { if (seq === planSeq) impactError.value = e.message }
  finally { if (seq === planSeq) impactBusy.value = false }
}
onMounted(async () => {
  try { options.value = await reconciliationOptions(); await search() }
  catch (e) { listError.value = e.message }
})
</script>

<style scoped>
.reconciliation { padding: 4px 0 16px; }
.reconciliation :deep(.el-form-item) { margin: 0 14px 10px 0; }
.detail-body { min-height: 60px; }
.detail-body h3 { margin: 0 0 6px; }
.detail-body h4 { margin: 20px 0 8px; }
.hint { color: var(--el-text-color-secondary); font-size: 13px; }
.el-pagination { margin-top: 10px; }
</style>
