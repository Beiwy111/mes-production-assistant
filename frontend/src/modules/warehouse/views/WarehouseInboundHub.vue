<template>
  <div class="warehouse-hub">
    <el-tabs v-model="activeTab" class="warehouse-hub__tabs">
      <el-tab-pane label="采购入库" name="purchase" lazy>
        <PurchaseInView />
      </el-tab-pane>
      <el-tab-pane label="成品入库" name="finished" lazy>
        <InboundView />
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import PurchaseInView from './PurchaseInView.vue'
import InboundView from './InboundView.vue'

const route = useRoute()
const router = useRouter()
// Resolve the lazy tab before mounting. Never navigate after the user has already selected a row.
const activeTab = computed({
  get: () => route.query.tab === 'purchase' ? 'purchase' : 'finished',
  set(tab) {
    if (tab !== route.query.tab) router.replace({ query: { ...route.query, tab } })
  }
})
</script>

<style scoped>
.warehouse-hub {
  padding: 0;
}

.warehouse-hub__tabs :deep(.el-tabs__header) {
  margin-bottom: 16px;
}

.warehouse-hub__tabs :deep(.el-tabs__item) {
  font-size: 15px;
  font-weight: 600;
}
</style>
