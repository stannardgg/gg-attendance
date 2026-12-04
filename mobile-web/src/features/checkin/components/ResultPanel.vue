<script setup lang="ts">
/**
 * 结果面板。
 * - 成功区分「按时签到（翠绿）」与「迟到（琥珀橙）」，统一全站色彩语义；
 * - 失败必须给"下一步"：是重试还是申诉，不能只写"签到失败"（§7.3）；
 * - 收敛面向工程的浮点阈值与基线降级字样，门禁明细仅展示可读结论；
 * - 冷却秒数 backoffLeft 与服务端权威 retryLeft 直接体现在按钮文案与禁用态上。
 */
import { computed, ref, watch } from 'vue'
import { GATE_ADVICE, GATE_LABEL } from '@/shared/api/errors'
import type { FinishData } from '@/shared/api/types'

const props = defineProps<{
  finish: FinishData | null
  gate?: string | null
  errorText?: string
  className?: string
  courseName?: string
  /** 当前登录学生的姓名。学生看自己的签到结果，姓名取自登录态，不额外请求。 */
  studentName?: string
  attempts: number
  canAppeal: boolean
  /** 服务端权威剩余次数（CR-023）。0 = 失败达上限，隐藏重试只留申诉。 */
  retryLeft?: number | null
  /** start 阶段就被 FA-3005 拒（旧票据偷跑）时置 true，与 retryLeft 二选一或同时生效 */
  retryBlocked?: boolean
  /** 失败退避剩余秒数；>0 时按钮置灰并实时倒数 */
  backoffLeft?: number
}>()

const emit = defineEmits<{ (e: 'retry'): void; (e: 'appeal'): void }>()

const passed = computed(() => !!props.finish?.passed)
const isLate = computed(() => passed.value && props.finish?.status === 'LATE')
const gateKey = computed(() => props.gate ?? props.finish?.rejectGate ?? '')
const gateTitle = computed(() => (gateKey.value ? GATE_LABEL[gateKey.value] || '签到未通过' : '签到未通过'))
const advice = computed(() =>
  gateKey.value ? GATE_ADVICE[gateKey.value] || '请调整后重试，或提交申诉。' : '请重试，或提交申诉。'
)
/**
 * 重试按钮的显隐：本地 attempts 只是展示兜底（刷新页面就清零，门禁不能靠它），
 * 服务端 retryLeft / FA-3005 才是权威（CR-023）。两个条件任一命中即隐藏。
 */
const canRetry = computed(
  () =>
    !passed.value &&
    props.attempts < 3 &&
    !props.retryBlocked &&
    !(props.retryLeft != null && props.retryLeft <= 0)
)

const cooling = computed(() => (props.backoffLeft ?? 0) > 0)
const remainChances = computed(() => {
  if (props.retryLeft != null && props.retryLeft > 0) return props.retryLeft
  return Math.max(1, 3 - props.attempts)
})
const retryBtnText = computed(() => {
  const tail = `剩余 ${remainChances.value} 次机会`
  if (cooling.value) return `${props.backoffLeft} 秒后可重试（${tail}）`
  return `再试一次（${tail}）`
})

/**
 * 成功页的时间以服务端 `checkinAt` 为准（契约 FinishData.checkinAt）。
 * 旧版人脸服务不回这个字段时退回「首次看到成功结果」的本机时间——仅用于展示，
 * 不参与任何判定；权威记录始终是 attendance.checkin_at。
 */
const localCheckinAt = ref('')
watch(
  () => props.finish?.passed,
  (ok) => {
    if (!ok) {
      localCheckinAt.value = ''
      return
    }
    if (!localCheckinAt.value && !props.finish?.checkinAt) {
      localCheckinAt.value = formatTime(new Date())
    }
  },
  { immediate: true }
)

const checkinAtText = computed(() => {
  const raw = props.finish?.checkinAt
  if (raw) return raw.replace('T', ' ').slice(0, 19)
  return localCheckinAt.value || '—'
})

function formatTime(d: Date): string {
  const p = (n: number) => String(n).padStart(2, '0')
  return (
    `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ` +
    `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
  )
}

/** 面向学生与任课老师的核验环节结论（不展示无参考系数的原始浮点分） */
const gateRows = computed(() => {
  const g = props.finish?.gates
  if (!g) return []
  const rows: { label: string; detail: string; ok: boolean }[] = []
  if (g.liveness) {
    rows.push({
      label: '真人活体核验',
      detail: g.liveness.passed ? '通过' : '未达标',
      ok: g.liveness.passed
    })
  }
  if (g.identity) {
    rows.push({
      label: '本人身份比对',
      detail: g.identity.passed ? '通过' : '未达标',
      ok: g.identity.passed
    })
  }
  if (g.actionCount) {
    const det = g.actionCount.detected ?? 0
    const req = g.actionCount.required ?? 0
    rows.push({
      label: '配合动作完成度',
      detail: req ? `${det} / ${req} 次` : g.actionCount.passed ? '通过' : '未完成',
      ok: g.actionCount.passed
    })
  }
  return rows
})
</script>

<template>
  <div class="result">
    <template v-if="passed">
      <div class="badge" :class="isLate ? 'warn' : 'ok'">✓</div>
      <h2 class="title">{{ isLate ? '签到完成（已记迟到）' : '签到成功' }}</h2>
      <p class="sub">{{ [className, courseName].filter(Boolean).join(' · ') }}</p>
      <van-cell-group inset style="margin-top: 18px; text-align: left">
        <van-cell v-if="studentName" title="姓名" :value="studentName" />
        <van-cell title="状态">
          <template #value>
            <span :class="isLate ? 'late-mark' : 'ok-mark'">
              {{ isLate ? '迟到' : '已签到' }}
            </span>
          </template>
        </van-cell>
        <van-cell title="时间" :value="checkinAtText" />
      </van-cell-group>
      <div style="margin-top: 22px">
        <van-button round block type="primary" @click="$router.replace('/')">完成</van-button>
      </div>
    </template>

    <template v-else>
      <div class="badge fail">×</div>
      <h2 class="title">{{ gateTitle }}</h2>
      <p class="sub">{{ errorText || advice }}</p>

      <van-notice-bar
        v-if="advice && errorText"
        wrapable
        :scrollable="false"
        type="warning"
        :text="advice"
        style="margin-top: 14px; text-align: left"
      />

      <van-collapse v-if="gateRows.length" style="margin-top: 12px; text-align: left">
        <van-collapse-item title="查看核验详情" name="gates">
          <van-cell v-for="r in gateRows" :key="r.label" :title="r.label">
            <template #value>
              <span :class="r.ok ? 'ok-mark' : 'fail-mark'">{{ r.detail }}</span>
            </template>
          </van-cell>
        </van-collapse-item>
      </van-collapse>

      <div class="actions">
        <van-button
          v-if="canRetry"
          round
          block
          type="primary"
          :disabled="cooling"
          @click="emit('retry')"
        >
          {{ retryBtnText }}
        </van-button>
        <van-button
          v-if="canAppeal"
          round
          block
          :type="canRetry ? 'default' : 'primary'"
          style="margin-top: 10px"
          @click="emit('appeal')"
        >
          提交申诉
        </van-button>
        <p v-if="!canRetry && !canAppeal" class="muted" style="margin-top: 12px">
          本次签到的申诉入口未开启。请联系任课老师说明情况。
        </p>
        <p v-if="!canRetry && canAppeal" class="muted" style="margin-top: 10px">
          超过三次识别失败，联系管理员。本场不能再刷脸，可提交申诉由老师人工核对。
        </p>
      </div>
    </template>
  </div>
</template>

<style scoped>
.result {
  padding: calc(28px + env(safe-area-inset-top)) 18px calc(24px + env(safe-area-inset-bottom));
  text-align: center;
  --van-cell-group-inset-padding: 0;
}
.badge {
  width: 68px;
  height: 68px;
  margin: 0 auto 14px;
  border-radius: 50%;
  font-size: 38px;
  font-weight: 700;
  line-height: 68px;
  color: #fff;
}
.badge.ok {
  background: var(--gg-success, #07c160);
}
.badge.warn {
  background: var(--gg-warning, #ff976a);
}
.badge.fail {
  background: var(--gg-danger, #ee0a24);
}
.title {
  font-size: 21px;
  margin: 0 0 6px;
}
.sub {
  color: #646566;
  font-size: 14px;
  line-height: 1.5;
  margin: 0;
}
.actions {
  margin-top: 22px;
}
.ok-mark {
  color: var(--gg-success, #07c160);
  font-size: 13px;
  font-weight: 600;
}
.late-mark {
  color: var(--gg-warning, #ff976a);
  font-size: 13px;
  font-weight: 600;
}
.fail-mark {
  color: var(--gg-danger, #ee0a24);
  font-size: 13px;
}
</style>
