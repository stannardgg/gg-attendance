<script setup lang="ts">
/**
 * 取景框与遮罩。
 * - 椭圆边缘贴合 SVG 描边环，按状态变色：
 *   detecting（浅蓝呼吸）→ warn（光线/姿态异常琥珀色）→ capturing（翠绿进度增长）→ submitting（核验脉冲）
 * - 多人时**立即盖住整个画面**并给出唯一处置（找地方单独签），
 *   而不是在学生正对镜头时弹一个小 toast —— 现场根本看不清。
 */
import { computed } from 'vue'

const props = withDefaults(
  defineProps<{
    blackHint?: boolean
    blocked?: string | null
    message?: string
    ringState?: 'detecting' | 'warn' | 'capturing' | 'submitting'
    progress?: number
  }>(),
  {
    ringState: 'detecting',
    progress: 0
  }
)

const clampedProgress = computed(() => Math.min(1, Math.max(0, props.progress)))
const dashOffset = computed(() => {
  if (props.ringState === 'submitting') return 0
  if (props.ringState === 'capturing') return Number((100 - clampedProgress.value * 100).toFixed(1))
  return 0
})
</script>

<template>
  <div class="overlay">
    <!-- 贴合椭圆边缘的动态取景环 -->
    <div v-if="!blocked" class="frame" :class="`is-${ringState}`">
      <svg class="ring-svg" viewBox="0 0 300 400" fill="none" aria-hidden="true">
        <ellipse class="ring-track" cx="150" cy="200" rx="145" ry="195" />
        <ellipse
          class="ring-arc"
          cx="150"
          cy="200"
          rx="145"
          ry="195"
          pathLength="100"
          stroke-dasharray="100"
          :stroke-dashoffset="dashOffset"
        />
      </svg>
    </div>

    <div v-if="blackHint && !blocked" class="tip warn">
      画面很暗，请往亮处站一点
    </div>

    <div v-if="blocked" class="blocked">
      <div class="icon">!</div>
      <div class="msg">{{ message || '当前无法继续' }}</div>
      <slot name="action" />
    </div>
  </div>
</template>

<style scoped>
.overlay {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  pointer-events: none;
}
.frame {
  position: relative;
  width: 64%;
  aspect-ratio: 3 / 4;
  max-height: 56vh;
  border-radius: 50% / 48%;
  box-shadow: 0 0 0 2000px rgba(0, 0, 0, 0.36);
}
.ring-svg {
  position: absolute;
  inset: -4px;
  width: calc(100% + 8px);
  height: calc(100% + 8px);
  overflow: visible;
}
.ring-track {
  stroke: rgba(255, 255, 255, 0.22);
  stroke-width: 4;
}
.ring-arc {
  stroke-width: 5;
  stroke-linecap: round;
  transform-origin: 150px 200px;
  transition: stroke 0.25s ease, stroke-dashoffset 0.22s linear;
}
/* 检测中：浅蓝呼吸 */
.frame.is-detecting .ring-arc {
  stroke: #6ecbff;
  animation: breathe 1.8s ease-in-out infinite;
}
/* 光线/姿态提示：琥珀色警示 */
.frame.is-warn .ring-arc {
  stroke: #ffb74d;
  animation: breathe 1.2s ease-in-out infinite;
}
/* 采集中：翠绿进度描边 */
.frame.is-capturing .ring-arc {
  stroke: #07c160;
}
/* 核验提交中：翠绿满环柔光脉冲 */
.frame.is-submitting .ring-arc {
  stroke: #07c160;
  animation: pulse-glow 1.1s ease-in-out infinite;
}
@keyframes breathe {
  0%,
  100% {
    opacity: 0.45;
  }
  50% {
    opacity: 1;
  }
}
@keyframes pulse-glow {
  0%,
  100% {
    opacity: 0.65;
    filter: drop-shadow(0 0 2px rgba(7, 193, 96, 0.4));
  }
  50% {
    opacity: 1;
    filter: drop-shadow(0 0 8px rgba(7, 193, 96, 0.85));
  }
}
@media (prefers-reduced-motion: reduce) {
  .frame.is-detecting .ring-arc,
  .frame.is-warn .ring-arc,
  .frame.is-submitting .ring-arc {
    animation: none;
  }
}
.tip {
  position: absolute;
  left: 16px;
  right: 16px;
  bottom: 12%;
  text-align: center;
  font-size: 14px;
  text-shadow: 0 1px 4px rgba(0, 0, 0, 0.75);
}
.tip.warn {
  color: #ffd666;
}
.blocked {
  pointer-events: auto;
  position: absolute;
  inset: 0;
  background: rgba(0, 0, 0, 0.82);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 24px;
  text-align: center;
}
.blocked .icon {
  width: 48px;
  height: 48px;
  border-radius: 50%;
  background: #ee0a24;
  color: #fff;
  font-size: 28px;
  font-weight: 700;
  line-height: 48px;
}
.blocked .msg {
  color: #fff;
  font-size: 16px;
  line-height: 1.5;
}
</style>
