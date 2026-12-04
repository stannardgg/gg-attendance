<script setup lang="ts">
/**
 * 本学期出勤率环形进度卡（出勤 / 迟到 / 缺勤 / 请假四维计数）。
 * 契约无聚合接口，用 size=1 的分状态分页请求仅取 total，轻量准确。
 * 出勤率 = (出勤 + 迟到) / (出勤 + 迟到 + 缺勤)；请假与免签不计入分母。
 */
import { computed, onMounted, ref } from 'vue'
import { api } from '@/shared/api/client'

defineProps<{
  /** 在「我的」页作为概览卡片时显示右箭头，点击直达考勤记录 */
  clickable?: boolean
}>()

const emit = defineEmits<{ (e: 'click'): void }>()

const stats = ref({ PRESENT: 0, LATE: 0, ABSENT: 0, LEAVE: 0 })

const rate = computed(() => {
  const s = stats.value
  const denom = s.PRESENT + s.LATE + s.ABSENT
  return denom ? Math.round(((s.PRESENT + s.LATE) / denom) * 100) : 100
})

const totalCount = computed(() => {
  const s = stats.value
  return s.PRESENT + s.LATE + s.ABSENT + s.LEAVE
})

const ringColor = computed(() => {
  if (!totalCount.value) return '#c8c9cc'
  return rate.value >= 90 ? '#07c160' : rate.value >= 75 ? '#ff976a' : '#ee0a24'
})

async function reload() {
  try {
    const keys = ['PRESENT', 'LATE', 'ABSENT', 'LEAVE'] as const
    const res = await Promise.all(
      keys.map((k) =>
        api.get<{ total: number }>('/api/v1/mobile/attendance/history', { page: 1, size: 1, status: k })
      )
    )
    const next = { PRESENT: 0, LATE: 0, ABSENT: 0, LEAVE: 0 }
    keys.forEach((k, i) => (next[k] = res[i].total ?? 0))
    stats.value = next
  } catch {
    /* 统计卡加载失败不阻塞主视图 */
  }
}

onMounted(() => void reload())
defineExpose({ reload })
</script>

<template>
  <div class="stat-wrap">
    <div class="stat-card card-gap" :class="{ clickable }" @click="clickable && emit('click')">
      <van-circle
        :rate="totalCount ? rate : 0"
        :current-rate="totalCount ? rate : 0"
        :speed="120"
        :stroke-width="90"
        size="80px"
        layer-color="#ebedf0"
        :color="ringColor"
        :text="totalCount ? `${rate}%` : '—'"
      />
      <div class="stat-main">
        <div class="stat-head">
          <span>本学期出勤率</span>
          <van-icon v-if="clickable" name="arrow" color="#969799" />
        </div>
        <div class="stat-grid">
          <div class="stat-item">
            <b style="color: var(--gg-success)">{{ stats.PRESENT }}</b>
            <span>出勤</span>
          </div>
          <div class="stat-item">
            <b style="color: var(--gg-warning)">{{ stats.LATE }}</b>
            <span>迟到</span>
          </div>
          <div class="stat-item">
            <b style="color: var(--gg-danger)">{{ stats.ABSENT }}</b>
            <span>缺勤</span>
          </div>
          <div class="stat-item">
            <b style="color: var(--gg-info)">{{ stats.LEAVE }}</b>
            <span>请假</span>
          </div>
        </div>
      </div>
    </div>
    <p v-if="!clickable && totalCount" class="muted rate-note">
      出勤率 =（出勤 + 迟到）÷（出勤 + 迟到 + 缺勤），请假与免签不计入
    </p>
  </div>
</template>

<style scoped>
.stat-card {
  display: flex;
  align-items: center;
  gap: 14px;
  background: #fff;
  border-radius: 12px;
  padding: 14px 16px;
}
.stat-card.clickable:active {
  background: #f2f3f5;
}
.stat-main {
  flex: 1;
  min-width: 0;
}
.stat-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: #646566;
  margin-bottom: 8px;
}
.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  text-align: center;
}
.stat-item b {
  display: block;
  font-size: 20px;
  font-variant-numeric: tabular-nums;
}
.stat-item span {
  font-size: 12px;
  color: var(--gg-muted);
}
.rate-note {
  margin: -4px 4px 12px;
  line-height: 1.5;
}
</style>
