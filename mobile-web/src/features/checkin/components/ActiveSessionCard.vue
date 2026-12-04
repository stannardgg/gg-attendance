<script setup lang="ts">
/**
 * 进行中签到的统一卡片。首页与签到入口页共用，避免两处各维护一套标签/倒计时逻辑
 * （此前入口页漏了 IN_PROGRESS 分支、倒计时静止，首页又漏了场次标题）。
 *
 * 倒计时按「收到数据时刻 + remainingSec」算绝对截止点，本地每秒刷新，不依赖父组件重绘；
 * 剩余 < 60s 变红闪烁，提醒学生赶紧刷脸。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { mmss } from '@/shared/utils'
import type { ActiveSession } from '@/shared/api/types'

const props = defineProps<{ session: ActiveSession }>()
const emit = defineEmits<{ (e: 'select', s: ActiveSession): void }>()

const now = ref(Date.now())
let deadline = Date.now() + props.session.remainingSec * 1000
let timer: number | undefined

watch(
  () => props.session.remainingSec,
  (v) => {
    deadline = Date.now() + v * 1000
    now.value = Date.now()
  }
)

onMounted(() => {
  timer = window.setInterval(() => (now.value = Date.now()), 1000)
})
onBeforeUnmount(() => window.clearInterval(timer))

const left = computed(() => Math.max(0, Math.ceil((deadline - now.value) / 1000)))
const urgent = computed(() => left.value > 0 && left.value < 60)

/** 申诉中优先于签到状态，失败达上限次之：标签不能与真实可做的事矛盾 */
const tagText = computed(() => {
  const s = props.session
  if (s.appealStatus === 'PENDING') return '申诉中'
  if (s.myStatus === 'PRESENT') return '已签到'
  if (s.myStatus === 'LATE') return '迟到'
  if ((s.retryLeft ?? 3) <= 0) return '识别失败'
  if (s.myStatus === 'IN_PROGRESS') return '进行中'
  return '待签到'
})

const tagType = computed<'primary' | 'success' | 'warning' | 'danger'>(() => {
  const s = props.session
  if (s.appealStatus === 'PENDING') return 'warning'
  if (s.myStatus === 'PRESENT') return 'success'
  // 迟到是警示，不是成功
  if (s.myStatus === 'LATE') return 'warning'
  if ((s.retryLeft ?? 3) <= 0) return 'danger'
  return 'primary'
})

const subtitle = computed(() => {
  const s = props.session
  return [s.courseName, s.title].filter(Boolean).join(' · ')
})

function hm(t?: string) {
  return t ? t.replace('T', ' ').slice(11, 16) : ''
}
const timeRange = computed(() => {
  const a = hm(props.session.startAt)
  const b = hm(props.session.endAt)
  return a && b ? `${a} – ${b}` : ''
})
</script>

<template>
  <van-cell-group inset class="card-gap">
    <van-cell :title="session.className" is-link @click="emit('select', session)">
      <template #label>
        <div class="sub">{{ subtitle }}</div>
        <div v-if="timeRange" class="sub">{{ timeRange }}</div>
      </template>
      <template #value>
        <div class="right">
          <span class="clock" :class="{ urgent }">{{ mmss(left) }}</span>
          <van-tag :type="tagType" plain>{{ tagText }}</van-tag>
        </div>
      </template>
    </van-cell>
  </van-cell-group>
</template>

<style scoped>
.sub {
  line-height: 1.5;
}
.right {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 6px;
}
.clock {
  font-variant-numeric: tabular-nums;
  color: var(--gg-info);
  font-size: 16px;
  font-weight: 600;
}
.clock.urgent {
  color: var(--gg-danger);
  animation: blink 1s ease-in-out infinite;
}
@keyframes blink {
  50% {
    opacity: 0.35;
  }
}
@media (prefers-reduced-motion: reduce) {
  .clock.urgent {
    animation: none;
  }
}
</style>
