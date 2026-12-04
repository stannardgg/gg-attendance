<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, messageOf } from '@/shared/api/client'
import { NoticeSocket } from '@/shared/ws/notice'
import { auth, refreshFaceStatus } from '@/shared/store/auth'
import ActiveSessionCard from '@/features/checkin/components/ActiveSessionCard.vue'
import { canEnterSession } from '@/features/checkin/sessionGuard'
import type { ActiveSession } from '@/shared/api/types'

const router = useRouter()
const loading = ref(false)
/** 首屏是否已加载过一次：骨架屏只在首次出现，后续刷新走下拉/静默更新 */
const loaded = ref(false)
const sessions = ref<ActiveSession[]>([])
const faceOk = computed(() => auth.faceStatus?.status === 'ACTIVE')
const faceRejected = computed(() => auth.faceStatus?.status === 'REJECTED')
const faceTagType = computed<'success' | 'warning' | 'danger'>(() => {
  if (faceOk.value) return 'success'
  if (faceRejected.value) return 'danger'
  return 'warning'
})
const faceLabel = computed(() => {
  switch (auth.faceStatus?.status) {
    case 'ACTIVE':
      return '人脸已通过审核'
    case 'PENDING_REVIEW':
      return '人脸待老师审核'
    case 'REJECTED':
      return '人脸被驳回，需要重新采集'
    default:
      return '还没采集人脸'
  }
})

let socket: NoticeSocket | null = null

async function load() {
  loading.value = true
  try {
    // 契约 sessions/active 返回列表（可为空数组），不是单条也不是 null
    sessions.value = await api.get<ActiveSession[]>('/api/v1/mobile/sessions/active')
    await refreshFaceStatus()
  } catch (err) {
    showToast(messageOf(err))
  } finally {
    loading.value = false
    loaded.value = true
  }
}

/** 下拉刷新：van-pull-refresh 用 v-model 控制转圈，加载完成自动收起 */
const refreshing = ref(false)
async function onRefresh() {
  await load()
  refreshing.value = false
}

function go(s: ActiveSession) {
  if (!canEnterSession(s, router)) return
  // 取消二维码后不再要求扫码：直接带 sid 进入签到入口，由入口页换票据
  router.push({ path: '/checkin', query: { sid: String(s.sessionId) } })
}

onMounted(() => {
  load()
  socket = new NoticeSocket(
    (e) => {
      if (e.type === 'EVT_SESSION_STARTED') showToast('老师发起了签到')
      load()
    },
    // 手机息屏/断网期间可能错过推送：恢复后补拉一次列表
    () => load()
  )
  socket.connect()
})

onBeforeUnmount(() => {
  socket?.close()
})
</script>

<template>
  <div class="page">
    <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
      <van-cell-group inset style="margin-bottom: 12px">
        <van-cell :title="auth.profile?.name || '同学'" :label="auth.profile?.className || ''">
          <template #value>
            <van-tag :type="faceTagType" plain>{{ faceLabel }}</van-tag>
          </template>
        </van-cell>
      </van-cell-group>

      <van-notice-bar
        v-if="!faceOk"
        wrapable
        :scrollable="false"
        :type="faceRejected ? 'danger' : 'warning'"
        :text="`${faceLabel}。未通过审核不能刷脸签到，点这里去采集。`"
        style="margin-bottom: 12px"
        @click="router.push('/face/enroll')"
      />

      <div class="section-title">进行中的签到</div>

      <van-skeleton v-if="!loaded" title :row="3" style="padding: 12px 4px" />
      <template v-else>
        <van-empty v-if="!sessions.length" description="现在没有进行中的签到">
          <template #default>
            <p class="hint">老师发起签到后，这场课会自动出现在这里，点进去刷脸即可。下拉可手动刷新。</p>
          </template>
        </van-empty>
        <ActiveSessionCard v-for="s in sessions" :key="s.sessionId" :session="s" @select="go" />
      </template>
    </van-pull-refresh>
  </div>
</template>

<style scoped>
.section-title {
  font-size: 13px;
  color: var(--gg-muted);
  margin: 4px 4px 8px;
}
:deep(.van-pull-refresh) {
  min-height: calc(100vh - 140px);
}
.hint {
  margin: 0 16px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--gg-muted);
  text-align: center;
}
</style>
