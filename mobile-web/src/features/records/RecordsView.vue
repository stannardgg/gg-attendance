<script setup lang="ts">
/**
 * 考勤记录（底部导航「考勤记录」）。
 *
 * 顶部是本人出勤统计卡：契约没有聚合接口，用 size=1 的分状态分页请求只取 total，
 * 比把全部历史拉下来再数轻得多，也不会因为分页没翻完而数偏。
 * 出勤率 = (出勤 + 迟到) / (出勤 + 迟到 + 缺勤)；请假、免签不计入分母。
 */
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, messageOf } from '@/shared/api/client'
import { fmtTime } from '@/shared/utils'
import AttendanceStatsCard from './AttendanceStatsCard.vue'
import type { MobileAttendance } from '@/shared/api/types'

const router = useRouter()
const items = ref<MobileAttendance[]>([])
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const loaded = ref(false)
const refreshing = ref(false)
const filter = ref('')

const statusLabel: Record<string, string> = {
  PRESENT: '已签到',
  LATE: '迟到',
  ABSENT: '缺勤',
  LEAVE: '请假',
  EXEMPT: '免签'
}
/** 全站统一语义：成功绿 / 迟到琥珀 / 缺勤红 / 请假蓝 / 免签灰 */
const statusColor: Record<string, string> = {
  PRESENT: 'var(--gg-success)',
  LATE: 'var(--gg-warning)',
  ABSENT: 'var(--gg-danger)',
  LEAVE: 'var(--gg-info)',
  EXEMPT: 'var(--gg-muted)'
}
const filterOptions = [
  { text: '全部', value: '' },
  { text: '已签到', value: 'PRESENT' },
  { text: '迟到', value: 'LATE' },
  { text: '缺勤', value: 'ABSENT' },
  { text: '请假', value: 'LEAVE' },
  { text: '免签', value: 'EXEMPT' }
]

const appealLabel: Record<string, string> = {
  PENDING: '申诉中',
  APPROVED: '申诉通过',
  REJECTED: '申诉被驳回',
  WITHDRAWN: '申诉已撤回'
}
const appealType: Record<string, 'warning' | 'success' | 'danger' | 'default'> = {
  PENDING: 'warning',
  APPROVED: 'success',
  REJECTED: 'danger',
  WITHDRAWN: 'default'
}

const statsCard = ref<InstanceType<typeof AttendanceStatsCard> | null>(null)

/* ---------------- 列表 ---------------- */

async function load(reset = false) {
  if (reset) page.value = 1
  loading.value = true
  try {
    const data = await api.get<{ items: MobileAttendance[]; total: number }>(
      '/api/v1/mobile/attendance/history',
      { page: page.value, size: 20, status: filter.value }
    )
    items.value = reset ? data.items ?? [] : [...items.value, ...(data.items ?? [])]
    total.value = data.total ?? 0
  } catch (err) {
    // 加载更多失败要回退页码，否则下次点击会跳过一页
    if (!reset && page.value > 1) page.value -= 1
    showToast(messageOf(err))
  } finally {
    loading.value = false
    loaded.value = true
  }
}

function loadMore() {
  if (loading.value || items.value.length >= total.value) return
  page.value += 1
  load()
}

async function onRefresh() {
  await Promise.all([load(true), statsCard.value?.reload()])
  refreshing.value = false
}

function showAppealEntry(it: MobileAttendance) {
  // 没申诉过：能申诉就给入口；申诉过：驳回/撤回后仍可重新申诉，其余只看进度
  return it.canAppeal && (!it.appealId || it.appealStatus === 'REJECTED' || it.appealStatus === 'WITHDRAWN')
}

onMounted(() => {
  void load(true)
})
</script>

<template>
  <div class="page">
    <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
      <AttendanceStatsCard ref="statsCard" />

      <div class="head">
        <span class="title">签到历史（{{ total }}）</span>
        <van-dropdown-menu>
          <van-dropdown-item v-model="filter" :options="filterOptions" @change="load(true)" />
        </van-dropdown-menu>
      </div>

      <van-skeleton v-if="!loaded" title :row="4" style="padding: 12px 4px" />
      <template v-else>
        <van-empty v-if="!items.length" description="还没有签到记录" />

        <van-cell-group v-for="(it, i) in items" :key="`${it.sessionId}-${i}`" inset class="card-gap">
          <van-cell :title="it.className" :label="[it.courseName, it.sessionTitle].filter(Boolean).join(' · ')">
            <template #value>
              <span class="st" :style="{ color: it.status ? statusColor[it.status] : 'var(--gg-muted)' }">
                {{ it.status ? statusLabel[it.status] : '未签到' }}
              </span>
            </template>
          </van-cell>
          <van-cell>
            <template #title>
              <span class="muted">{{ fmtTime(it.checkinAt) }}</span>
            </template>
            <template #value>
              <div class="actions">
                <van-tag
                  v-if="it.appealId && it.appealStatus"
                  size="medium"
                  plain
                  :type="appealType[it.appealStatus] || 'default'"
                  @click="router.push(`/appeal/${it.sessionId}`)"
                >
                  {{ appealLabel[it.appealStatus] || '申诉' }}
                </van-tag>
                <van-button
                  v-if="showAppealEntry(it)"
                  size="mini"
                  plain
                  type="primary"
                  @click="router.push(`/appeal/${it.sessionId}`)"
                >
                  {{ it.appealId ? '重新申诉' : '申诉' }}
                </van-button>
                <van-button
                  v-else-if="it.appealId"
                  size="mini"
                  plain
                  @click="router.push(`/appeal/${it.sessionId}`)"
                >
                  查看进度
                </van-button>
              </div>
            </template>
          </van-cell>
        </van-cell-group>

        <div v-if="items.length < total" style="margin: 12px 0">
          <van-button block plain :loading="loading" @click="loadMore">加载更多</van-button>
        </div>
      </template>
    </van-pull-refresh>
  </div>
</template>

<style scoped>
:deep(.van-pull-refresh) {
  min-height: calc(100vh - 140px);
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 0 4px 8px;
}
.title {
  font-size: 13px;
  color: var(--gg-muted);
}
.st {
  font-size: 13px;
}
.actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
}
</style>
