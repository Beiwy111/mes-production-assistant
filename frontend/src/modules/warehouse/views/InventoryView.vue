<template>
  <div class="inventory-page">
    <el-tabs v-model="activeTab" class="inventory-tabs">
      <el-tab-pane label="成品库" name="finished" lazy>
        <CatalogSection
          title="成品库"
          warehouse-label="成品仓 FG-WH"
          :rows="finishedRows"
          :loading="loading"
          v-model:keyword="finishedKeyword"
          v-model:category-filter="finishedCategory"
          @refresh="loadData"
        />
      </el-tab-pane>

      <el-tab-pane label="原材料库" name="raw" lazy>
        <CatalogSection
          title="原材料库"
          warehouse-label="原材料仓"
          :rows="rawRows"
          :loading="loading"
          v-model:keyword="rawKeyword"
          v-model:category-filter="rawCategory"
          @refresh="loadData"
        />
      </el-tab-pane>

      <el-tab-pane label="出入库记录" name="flow" lazy>
        <div class="catalog-shell">
          <div class="catalog-toolbar">
            <div class="catalog-toolbar__left">
              <div class="catalog-toolbar__title">出入库记录</div>
              <span class="catalog-toolbar__meta">共 {{ filteredFlows.length }} 条</span>
            </div>
            <div class="catalog-toolbar__filters">
              <el-radio-group v-model="flowSource" aria-label="记录来源">
                <el-radio-button value="ledger">库存过账流水</el-radio-button>
                <el-radio-button value="operations">业务操作记录</el-radio-button>
              </el-radio-group>
              <el-input v-model="flowKeyword" clearable placeholder="物料编码 / 名称 / 单据" style="width: 240px" />
              <el-select v-model="flowDirection" clearable placeholder="方向" style="width: 120px">
                <el-option label="入库" value="入" />
                <el-option label="出库" value="出" />
              </el-select>
              <el-button type="primary" @click="loadData">刷新</el-button>
            </div>
          </div>
          <div class="catalog-main catalog-main--full pi-table-wrap--compact">
            <el-table
              :data="pageData"
              border
              stripe
              style="width:100%"
              v-loading="loading"
              class="catalog-table"
            >
              <el-table-column prop="flowType" label="业务类型" min-width="100" show-overflow-tooltip />
              <el-table-column prop="materialCode" label="物料编码" min-width="110" show-overflow-tooltip />
              <el-table-column prop="materialName" label="物料名称" min-width="140" show-overflow-tooltip />
              <el-table-column prop="direction" label="方向" width="72" align="center">
                <template #default="{ row }">
                  <el-tag :type="row.direction === '入' ? 'success' : 'warning'" size="small">
                    {{ row.direction }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="quantity" label="数量" min-width="90" align="right" />
              <el-table-column prop="warehouseCode" label="仓库" min-width="90" align="center" />
              <el-table-column prop="locationCode" label="库位储位" min-width="180" show-overflow-tooltip>
                <template #default="{ row }">{{ row.slotLabel || row.locationCode || '—' }}</template>
              </el-table-column>
              <el-table-column prop="batchNo" label="批次" min-width="120" show-overflow-tooltip />
              <el-table-column prop="refNo" label="关联单据" min-width="130" show-overflow-tooltip />
              <el-table-column prop="operator" label="操作人" min-width="90" show-overflow-tooltip />
              <el-table-column label="时间" min-width="160" show-overflow-tooltip>
                <template #default="{ row }">{{ formatCompactDateTime(row.createdAt) }}</template>
              </el-table-column>
            </el-table>
            <el-pagination v-model:current-page="pageNum" :page-size="pageSize" :total="filteredFlows.length" hide-on-single-page background layout="prev, pager, next" />
          </div>
        </div>
      </el-tab-pane>
      <el-tab-pane label="库存异常联查" name="reconcile" lazy>
        <InventoryReconciliation />
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup>
import { usePagedRows } from '@/composables/useRuoyiTable'
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import CatalogSection from '../components/InventoryCatalogSection.vue'
import InventoryReconciliation from '../components/InventoryReconciliation.vue'
import { fetchWarehouseCatalog, fetchWarehouseTransactions } from '@/modules/warehouse/api/warehouse'
import { formatCompactDateTime } from '@/utils/formatCompactDateTime'
import { useMesStore } from '@/stores/mes'

const mes = useMesStore()
const route = useRoute()
const activeTab = ref('finished')
const loading = ref(false)
const catalogRows = ref([])
const transactionRows = ref([])
const finishedKeyword = ref('')
const rawKeyword = ref('')
const finishedCategory = ref('')
const rawCategory = ref('')
const flowKeyword = ref('')
const flowSource = ref('ledger')
const flowDirection = ref('')

const finishedRows = computed(() =>
  catalogRows.value.filter((row) => row.warehouseCategory === 'FINISHED')
)
const rawRows = computed(() =>
  catalogRows.value.filter((row) => row.warehouseCategory !== 'FINISHED')
)

const filteredFlows = computed(() => {
  const kw = flowKeyword.value.trim().toLowerCase()
  const rows = flowSource.value === 'ledger' ? transactionRows.value : mes.stockFlows || []
  return rows.filter((row) => {
    if (flowDirection.value && row.direction !== flowDirection.value) return false
    if (!kw) return true
    return [row.id, row.flowType, row.materialCode, row.materialName, row.batchNo, row.refNo, row.operator]
      .some((v) => String(v || '').toLowerCase().includes(kw))
  }).sort((a,b) => String(b.createdAt).localeCompare(String(a.createdAt)))
})

// Catalog, posting ledger and operations come from independent sources.
const source = computed(() => activeTab.value === 'flow' ? flowSource.value
  : activeTab.value === 'reconcile' ? null : 'catalog')
let sequence = 0
async function loadData() {
  const ticket = ++sequence
  loading.value = !!source.value
  try {
    if (source.value === 'catalog') {
      const catalog = await fetchWarehouseCatalog()
      if (ticket === sequence) catalogRows.value = catalog || []
    } else if (source.value === 'ledger') {
      const transactions = await fetchWarehouseTransactions()
      if (ticket === sequence) transactionRows.value = transactions || []
    } else if (source.value === 'operations') {
      await mes.hydrateFromApi({ force: true })
    }
  } finally {
    if (ticket === sequence) loading.value = false
  }
}

watch(
  () => route.query.tab,
  (tab) => {
    if (['flow', 'raw', 'finished', 'reconcile'].includes(tab)) {
      activeTab.value = tab
    }
  },
  { immediate: true }
)
watch(source, loadData, { immediate: true })

const { pageNum, pageSize, pageData } = usePagedRows(filteredFlows, [flowKeyword, flowDirection, flowSource], 20)
</script>

<style scoped>
.inventory-page {
  min-height: 100%;
  background: #f5f7fa;
}

.inventory-tabs :deep(.el-tabs__header) {
  margin: 0;
  padding: 12px 16px 0;
  background: #fff;
}

.inventory-tabs :deep(.el-tabs__content) {
  padding: 0;
}

.catalog-shell {
  margin: 12px 16px 16px;
  background: #fff;
  border: 1px solid #ebeef5;
  border-radius: 8px;
  overflow: hidden;
}

.catalog-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 16px;
  border-bottom: 1px solid #ebeef5;
  background: #fafafa;
}

.catalog-toolbar__left {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.catalog-toolbar__title {
  font-size: 16px;
  font-weight: 600;
  color: #303133;
}

.catalog-toolbar__meta {
  font-size: 12px;
  color: #909399;
}

.catalog-toolbar__filters {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.catalog-main {
  padding: 12px;
  overflow: auto;
}

.catalog-main--full {
  min-height: 520px;
}

.catalog-table {
  width: 100%;
}
</style>
