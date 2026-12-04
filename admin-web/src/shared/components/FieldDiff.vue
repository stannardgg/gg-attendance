<script setup lang="ts">
import type { DiffLine } from '@/shared/utils/profileDiff'

defineProps<{
  lines: DiffLine[]
}>()
</script>

<template>
  <div>
    <div v-for="line in lines" :key="line.label" class="diff">
      <span class="diff-label">{{ line.label }}</span>
      <span class="diff-from">{{ line.from }}</span>
      <span class="diff-arrow">→</span>
      <span class="diff-to">{{ line.to }}</span>
    </div>
  </div>
</template>

<style scoped>
.diff {
  display: flex;
  align-items: baseline;
  gap: 6px;
  font-size: 13px;
  line-height: 1.7;
}
.diff-label {
  color: #909399;
  min-width: 48px;
}
.diff-from {
  color: #909399;
  text-decoration: line-through;
}
.diff-arrow {
  color: #c0c4cc;
}
.diff-to {
  color: #1f2d3d;
  font-weight: 500;
}
</style>
