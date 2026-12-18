<template>
  <router-view />
</template>

<script setup>
import { useProductionRealtime } from '@/modules/realtime/useProductionRealtime'
useProductionRealtime()
</script>
