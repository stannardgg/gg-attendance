<script setup lang="ts">
/**
 * 签到入口。
 *
 * 取消二维码后这一步的职责变简单了：学生点哪一场就换哪一场的票据，
 * 换到票据后**直接进采集页**，不再要求额外点一次"开始"——点场次本身就是意图。
 * 采集页顶部常驻「班级 · 课程」，所以这里不需要再放一层确认页。
 * 没带 sid（直接访问 /checkin）时，把本班进行中的场次列出来供选择。
 * 换不到票据时按错误码给下一步 —— "签到失败"四个字对学生没有任何用。
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, ApiError, messageOf } from '@/shared/api/client'
import { refreshFaceStatus } from '@/shared/store/auth'
import { useSafeBack } from '@/shared/utils/nav'
import type { ActiveSession, JoinData } from '@/shared/api/types'
import { setJoin } from '../store'
import { currentPosition, GeoError, geoMessage, type GeoFix } from '../composables/useGeolocation'
import ActiveSessionCard from '../components/ActiveSessionCard.vue'
import { canEnterSession } from '../sessionGuard'

const route = useRoute()
const router = useRouter()
const safeBack = useSafeBack()

const sid = ref(Number(route.query.sid))
const loading = ref(true)
const locating = ref(false)
const failCode = ref('')
const failText = ref('')
const failedSid = ref(0)
const sessions = ref<ActiveSession[]>([])
/** 最近一次定位结果：成功带精度，失败带可执行的下一步，页面上显式展示而不是笼统报 FA-3010 */
const geoFix = ref<GeoFix | null>(null)
const geoErr = ref('')

const hasSession = computed(() => Number.isFinite(sid.value) && sid.value > 0)

async function join(target = sid.value) {
  if (!Number.isFinite(target) || target <= 0) {
    loading.value = false
    await loadSessions()
    return
  }
  loading.value = true
  locating.value = true
  failCode.value = ''
  failText.value = ''
  failedSid.value = target
  try {
    // CR-030：先取一次定位再换票。取不到也照常请求 —— 本场是否强制位置
    // 由服务端按会话配置决定（必填时返回 FA-3010），客户端不替服务端做判断。
    geoFix.value = null
    geoErr.value = ''
    const fix = await currentPosition({ timeoutMs: 8000 })
      .catch((e: unknown) => {
        geoErr.value = e instanceof GeoError ? geoMessage(e.reason) : geoMessage('unavailable')
        return null
      })
      .finally(() => { locating.value = false })
    geoFix.value = fix
    // 无请求体时后端按「未提供位置」处理；有定位才带 location
    const data = await api.post<JoinData>(
      `/api/v1/mobile/sessions/${target}/join`,
      fix ? { location: fix } : undefined
    )
    sid.value = target
    setJoin(target, data)
    // 人脸状态在入口处核实一次：审核被驳回的学生不该走到采集页才失败
    void refreshFaceStatus()
    // 直接进采集页：多一次"开始"点击没有任何信息增量
    router.replace(`/checkin/${target}`)
  } catch (err) {
    if (err instanceof ApiError) {
      failCode.value = err.code
      failText.value = err.message || messageOf(err)
    } else {
      failCode.value = 'NETWORK'
      failText.value = messageOf(err)
    }
    await loadSessions()
  } finally {
    loading.value = false
  }
}

async function loadSessions() {
  try {
    sessions.value = await api.get<ActiveSession[]>('/api/v1/mobile/sessions/active')
  } catch {
    sessions.value = []
  }
}

function enter(s: ActiveSession) {
  if (!canEnterSession(s, router)) return
  void join(s.sessionId)
}

/**
 * 定位胶囊：只在定位类失败（或拿到了定位）时有意义。
 * 精度 > 100m（FA-3012）单独提示移步窗边——数值让学生知道离达标还有多远。
 */
const geoCapsule = computed<{ type: 'success' | 'warning' | 'danger'; text: string; tip?: string } | null>(() => {
  if (geoFix.value) {
    const acc = geoFix.value.accuracyM
    const accText = acc != null ? ` · 精度 ±${acc}m` : ''
    if (failCode.value === 'FA-3012' || (acc != null && acc > 100)) {
      return {
        type: 'warning',
        text: `定位精度不足${accText}`,
        tip: '室内 GPS 偏差大，请移步窗边或室外，等精度数值变小后再点「重新定位」。'
      }
    }
    if (failCode.value === 'FA-3011') {
      return { type: 'danger', text: `定位成功${accText}，但不在签到范围内`, tip: '请回到教室附近后重新定位。' }
    }
    return { type: 'success', text: `定位成功${accText}` }
  }
  if (geoErr.value) return { type: 'danger', text: '未获取到位置', tip: geoErr.value }
  return null
})

const faceHint = computed(() => {
  if (failCode.value === 'FA-4006') return '你的人脸档案还没通过审核，先完成采集与审核再来签到。'
  return ''
})

onMounted(() => {
  void join()
})

const advice: Record<string, string> = {
  'FA-3001': '这场签到已经结束了，下一次课再签。',
  'FA-3003': '你已经签过了，不用重复签。',
  'FA-3004': '这场的应到名单里没有你，说明你不是这个班的学生。请联系任课老师核对名单。',
  'FA-3005': '本场签到的识别失败次数已达上限，不能再刷脸了。',
  'FA-3010': '没有拿到你的位置。请允许浏览器定位，或到窗边、室外后重试。',
  'FA-3011': '你和老师不在同一个范围内。请回到教室附近再签。',
  'FA-3012': '定位精度太差，系统无法判断你是否在现场。请到窗边或室外重试。',
  'FA-4006': '人脸档案未通过审核，先采集并通过审核。',
  'FA-5001': '你已提交本次申诉，等老师处理即可，这场不用再签到。'
}

/** 失败次数达上限时，入口页直接给申诉按钮：这是该场次唯一有意义的动作 */
const canAppealHere = computed(() => failCode.value === 'FA-3005' && hasSession.value)

/** 定位类失败给「重新定位」按钮：让学生原地重试，而不是回首页再点一遍 */
const canRetryLocation = computed(() =>
  ['FA-3010', 'FA-3011', 'FA-3012'].includes(failCode.value) && failedSid.value > 0
)

function retryWithLocation() {
  if (failedSid.value > 0) void join(failedSid.value)
}
</script>

<template>
  <div>
    <van-nav-bar title="进入签到" left-arrow fixed placeholder safe-area-inset-top @click-left="safeBack" />
  <div class="page">
    <div v-if="loading" class="center" style="height: 60vh">
      <van-loading size="24">{{ locating ? '正在获取位置…' : '正在进入签到…' }}</van-loading>
    </div>

    <!-- 换不到票据：按错误码给不同的下一步 -->
    <template v-else>
      <template v-if="hasSession">
        <van-empty image="error" :description="failText" />
        <p class="muted" style="text-align: center; margin: -12px 20px 18px">
          {{ advice[failCode] || '如果反复失败，请联系任课老师。' }}
        </p>

        <div v-if="geoCapsule" class="geo" :class="geoCapsule.type">
          <van-icon :name="geoCapsule.type === 'success' ? 'location-o' : 'warning-o'" />
          <div>
            <div class="geo-text">{{ geoCapsule.text }}</div>
            <div v-if="geoCapsule.tip" class="geo-tip">{{ geoCapsule.tip }}</div>
          </div>
        </div>

        <div v-if="faceHint" style="margin: 0 16px 14px">
          <van-button round block type="primary" @click="router.push('/face/enroll')">
            去采集人脸
          </van-button>
        </div>

        <div v-if="canAppealHere" style="margin: 0 16px 14px">
          <van-button round block type="primary" @click="router.push(`/appeal/${sid}`)">
            提交申诉，让老师核对
          </van-button>
        </div>

        <!-- 定位类失败：原地重试比回首页再点一次少两步，也避免学生以为「签不了」 -->
        <div v-if="canRetryLocation" style="margin: 0 16px 14px">
          <van-button round block type="primary" @click="retryWithLocation">
            重新定位并进入
          </van-button>
        </div>
      </template>

      <div class="section-title">当前进行中的签到</div>
      <van-empty
        v-if="!sessions.length"
        description="现在没有进行中的签到，等老师发起后再来"
      />
      <ActiveSessionCard v-for="s in sessions" :key="s.sessionId" :session="s" @select="enter" />

      <div style="margin: 22px 16px 0">
        <van-button round block plain type="primary" @click="router.replace('/')">回到首页</van-button>
      </div>
    </template>
  </div>
  </div>
</template>

<style scoped>
.section-title {
  font-size: 13px;
  color: #969799;
  margin: 4px 4px 8px;
}
.geo {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin: 0 4px 14px;
  padding: 10px 12px;
  border-radius: 10px;
  font-size: 13px;
  line-height: 1.5;
}
.geo.success {
  background: #e8f8ef;
  color: #07803f;
}
.geo.warning {
  background: #fff7e6;
  color: #d46b08;
}
.geo.danger {
  background: #fdecee;
  color: #c4152a;
}
.geo-text {
  font-weight: 600;
}
.geo-tip {
  margin-top: 2px;
}
</style>
