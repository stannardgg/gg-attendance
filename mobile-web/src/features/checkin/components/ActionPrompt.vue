<script setup lang="ts">
/**
 * 动作指令区（多模态引导：方向/缩放微缩动画 + 大字指令 + 真实服务端进度条）。
 * 指令文字要一眼可读（学生举着手机看），所以字号跟视口走、不放在小标签里；
 * 进度条只反映服务端回传的 progress，不做本地"猜"的动画。
 */
import type { FaceAction } from '@/shared/api/types'

defineProps<{
  action?: FaceAction | string | null
  instruction: string
  hint?: string
  progress: number
  windowLeft: number
  detected: number
  required: number
}>()
</script>

<template>
  <div class="prompt">
    <div class="top">
      <!-- 4 类动作的直观方向/远近微缩示意 -->
      <div v-if="action" class="cue" :class="`act-${action}`" aria-hidden="true">
        <svg viewBox="0 0 48 48" fill="none">
          <!-- 头部轮廓 -->
          <g class="head-glyph">
            <ellipse cx="24" cy="22" rx="9" ry="11.5" stroke="currentColor" stroke-width="2.4" />
            <path d="M12 41c2.2-5 6.5-7.5 12-7.5s9.8 2.5 12 7.5" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" />
          </g>
          <!-- 左转箭头 -->
          <path
            v-if="action === 'TURN_LEFT'"
            class="dir-arrow"
            d="M13 10H5m0 0l3.5-3.5M5 10l3.5 3.5"
            stroke="#6ecbff"
            stroke-width="2.4"
            stroke-linecap="round"
            stroke-linejoin="round"
          />
          <!-- 右转箭头 -->
          <path
            v-else-if="action === 'TURN_RIGHT'"
            class="dir-arrow"
            d="M35 10h8m0 0l-3.5-3.5M43 10l-3.5 3.5"
            stroke="#6ecbff"
            stroke-width="2.4"
            stroke-linecap="round"
            stroke-linejoin="round"
          />
          <!-- 靠近（放大四角向内/放大提示） -->
          <path
            v-else-if="action === 'MOVE_CLOSER'"
            class="dir-arrow"
            d="M6 14V7h7M42 14V7h-7"
            stroke="#6ecbff"
            stroke-width="2.4"
            stroke-linecap="round"
            stroke-linejoin="round"
          />
          <!-- 离远（向内收缩提示） -->
          <path
            v-else-if="action === 'MOVE_AWAY'"
            class="dir-arrow"
            d="M13 7v7H6M35 7v7h7"
            stroke="#6ecbff"
            stroke-width="2.4"
            stroke-linecap="round"
            stroke-linejoin="round"
          />
        </svg>
      </div>

      <div class="text-col">
        <div class="instr">{{ instruction || '请按提示完成动作' }}</div>
        <div v-if="hint" class="hint">{{ hint }}</div>
      </div>
    </div>

    <div class="bar">
      <div class="fill" :style="{ width: `${Math.round(Math.min(1, Math.max(0, progress)) * 100)}%` }" />
    </div>

    <div class="meta">
      <span v-if="required">动作进度 {{ detected }} / {{ required }}</span>
      <span v-else>请配合完成动作</span>
      <span>剩余 {{ windowLeft }}s</span>
    </div>
  </div>
</template>

<style scoped>
.prompt {
  background: rgba(15, 18, 24, 0.68);
  border: 1px solid rgba(255, 255, 255, 0.14);
  border-radius: 14px;
  padding: 12px 14px;
  color: #fff;
  backdrop-filter: blur(10px);
  -webkit-backdrop-filter: blur(10px);
}
.top {
  display: flex;
  align-items: center;
  gap: 12px;
}
.cue {
  flex: 0 0 auto;
  width: 46px;
  height: 46px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.1);
  display: flex;
  align-items: center;
  justify-content: center;
  color: #fff;
}
.cue svg {
  width: 38px;
  height: 38px;
}
.head-glyph {
  transform-origin: 24px 24px;
}
.act-MOVE_CLOSER .head-glyph {
  animation: zoom-in 1.3s ease-in-out infinite;
}
.act-MOVE_AWAY .head-glyph {
  animation: zoom-out 1.3s ease-in-out infinite;
}
.act-TURN_LEFT .head-glyph {
  animation: pan-left 1.3s ease-in-out infinite;
}
.act-TURN_RIGHT .head-glyph {
  animation: pan-right 1.3s ease-in-out infinite;
}
@keyframes zoom-in {
  0%,
  100% {
    transform: scale(0.84);
  }
  55% {
    transform: scale(1.12);
  }
}
@keyframes zoom-out {
  0%,
  100% {
    transform: scale(1.1);
  }
  55% {
    transform: scale(0.8);
  }
}
@keyframes pan-left {
  0%,
  100% {
    transform: translateX(3px);
  }
  55% {
    transform: translateX(-5px);
  }
}
@keyframes pan-right {
  0%,
  100% {
    transform: translateX(-3px);
  }
  55% {
    transform: translateX(5px);
  }
}
@media (prefers-reduced-motion: reduce) {
  .head-glyph {
    animation: none !important;
  }
}
.text-col {
  flex: 1 1 auto;
  min-width: 0;
}
.instr {
  font-size: 20px;
  font-weight: 700;
  line-height: 1.35;
  letter-spacing: 0.5px;
}
.hint {
  margin-top: 4px;
  font-size: 14px;
  color: #ffd666;
}
.bar {
  margin-top: 10px;
  height: 6px;
  border-radius: 3px;
  background: rgba(255, 255, 255, 0.22);
  overflow: hidden;
}
.fill {
  height: 100%;
  background: #07c160;
  transition: width 0.25s linear;
}
.meta {
  margin-top: 6px;
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  color: rgba(255, 255, 255, 0.78);
  font-variant-numeric: tabular-nums;
}
</style>
