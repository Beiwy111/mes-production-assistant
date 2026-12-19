<template>
  <RoleWorkbenchScreen
    :data="data"
    :loading="loading"
    theme="admin"
    :filter-days="days"
    @refresh="load"
    @filter-change="onFilterChange"
  >
    <template #header-actions>
      <el-button v-if="operationsEnabled" type="primary" plain size="small" @click="$router.push('/system/distributed')">分布式运行监控</el-button>
      <el-button v-if="replicationEnabled" size="small" @click="$router.push('/system/replication')">读写分离</el-button>
      <el-button v-if="operationsEnabled" size="small" @click="$router.push('/system/operations')">运行监控</el-button>
      <el-button
        class="global-ai-button"
        type="primary"
        size="small"
        round
        :loading="aiLoading"
        @click="aiVisible = true"
      >
        <el-icon><MagicStick /></el-icon>
        一键生成AI全局分析
      </el-button>
    </template>
  </RoleWorkbenchScreen>

  <FinanceAiAnalysisDialog
    v-model="aiVisible"
    analysis-type="global"
    :days="days"
    @loading-change="aiLoading = $event"
  />
</template>

<script setup>
import { ref } from 'vue'
import { MagicStick } from '@element-plus/icons-vue'
import RoleWorkbenchScreen from '@/components/workbench/RoleWorkbenchScreen.vue'
import FinanceAiAnalysisDialog from '@/components/workbench/FinanceAiAnalysisDialog.vue'
import { useRoleWorkbenchDashboard } from '@/composables/useRoleWorkbenchDashboard'

const { loading, data, load, days, onFilterChange } = useRoleWorkbenchDashboard('admin')
const aiVisible = ref(false)
const aiLoading = ref(false)
const operationsEnabled = import.meta.env.VITE_TRAINING_OPERATIONS === 'true'
const replicationEnabled = operationsEnabled || import.meta.env.VITE_TRAINING_REPLICATION === 'true'
</script>

<style scoped>
:deep(.lite-topbar), :deep(.lite-topbar__tools) {
  flex-wrap: wrap;
  row-gap: 8px;
}
:deep(.lite-topbar__tools .el-button + .el-button) { margin-left: 0; }

.global-ai-button {
  border: 0;
  color: #073848;
  background: linear-gradient(135deg, #a7edff 0%, #00beff 100%);
  box-shadow: 0 4px 14px rgba(0, 190, 255, 0.24);
}

.global-ai-button:hover,
.global-ai-button:focus {
  color: #062e3d;
  background: linear-gradient(135deg, #c8f4ff 0%, #43ceff 100%);
}
</style>
