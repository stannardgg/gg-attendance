<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { VideoPlay } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { api, messageOf } from '@/shared/api/client'
import type { AppealRow, Overview, SessionRow } from '@/shared/api/types'

const router = useRouter()
const loading = ref(true)
const overview = ref<Overview>({
  todaySessions: 0,
  todayExpected: 0,
  todayPresent: 0,
  todayRate: 0,
  pendingAppeals: 0,
  trend: []
})
const appeals = ref<AppealRow[]>([])
const activeSessions = ref<SessionRow[]>([])
const recentSessions = ref<SessionRow[]>([])

/* ---------------- 近 7 天 SVG 趋势图（零重型依赖，修复单数据点空白与日期错位） ---------------- */

const SVG_W = 560
const SVG_H = 160
const PAD = { left: 40, right: 18, top: 16, bottom: 28 }
const PLOT_W = SVG_W - PAD.left - PAD.right
const PLOT_H = SVG_H - PAD.top - PAD.bottom

interface PlotPoint {
  x: number
  y: number
  date: string
  shortDate: string
  rate: number
}

const plotPoints = computed<PlotPoint[]>(() => {
  const list = overview.value.trend ?? []
  if (!list.length) return []
  return list.map((p, i) => {
    const ratio = list.length === 1 ? 0.5 : i / (list.length - 1)
    const clamped = Math.max(0, Math.min(1, p.rate ?? 0))
    return {
      x: PAD.left + ratio * PLOT_W,
      y: PAD.top + (1 - clamped) * PLOT_H,
      date: p.date,
      shortDate: p.date.slice(5),
      rate: clamped
    }
  })
})

const linePath = computed(() => {
  const pts = plotPoints.value
  if (pts.length < 2) return ''
  return pts.map((p, i) => `${i === 0 ? 'M' : 'L'}${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(' ')
})

const areaPath = computed(() => {
  const pts = plotPoints.value
  if (pts.length < 2) return ''
  const baseY = (PAD.top + PLOT_H).toFixed(1)
  const first = pts[0]
  const last = pts[pts.length - 1]
  return `${linePath.value} L${last.x.toFixed(1)},${baseY} L${first.x.toFixed(1)},${baseY} Z`
})

const hoverIdx = ref<number | null>(null)
const hoveredPoint = computed(() => (hoverIdx.value != null ? plotPoints.value[hoverIdx.value] ?? null : null))

const yTicks = [
  { label: '100%', y: PAD.top },
  { label: '50%', y: PAD.top + PLOT_H * 0.5 },
  { label: '0%', y: PAD.top + PLOT_H }
]

/* ---------------- 考勤构成环图 + 班级出勤率排行（聚合近期场次） ---------------- */

const statusSlices = computed(() => {
  let present = 0
  let late = 0
  let absent = 0
  for (const s of recentSessions.value) {
    present += s.presentCount || 0
    late += s.lateCount || 0
    absent += Math.max(0, (s.expectedCount || 0) - (s.presentCount || 0) - (s.lateCount || 0))
  }
  const sum = present + late + absent
  const C = 2 * Math.PI * 42
  if (!sum) return { sum: 0, items: [] as { label: string; count: number; pct: string; color: string; dash: string; offset: number }[] }
  const raw = [
    { label: '准时出勤', count: present, color: '#22c55e' },
    { label: '迟到', count: late, color: '#f59e0b' },
    { label: '缺勤/未签', count: absent, color: '#ef4444' }
  ]
  let acc = 0
  const items = raw.map((it) => {
    const len = (it.count / sum) * C
    const slice = {
      ...it,
      pct: `${((it.count / sum) * 100).toFixed(1)}%`,
      dash: `${len.toFixed(2)} ${(C - len).toFixed(2)}`,
      offset: -acc
    }
    acc += len
    return slice
  })
  return { sum, items }
})

const classRanking = computed(() => {
  const map = new Map<number, { classId: number; name: string; arrived: number; expected: number }>()
  for (const s of recentSessions.value) {
    if (!s.expectedCount) continue
    const cur = map.get(s.classId) ?? {
      classId: s.classId,
      name: s.className || `班级 #${s.classId}`,
      arrived: 0,
      expected: 0
    }
    cur.arrived += (s.presentCount || 0) + (s.lateCount || 0)
    cur.expected += s.expectedCount || 0
    map.set(s.classId, cur)
  }
  return [...map.values()]
    .filter((x) => x.expected > 0)
    .map((x) => ({ ...x, rate: x.arrived / x.expected }))
    .sort((a, b) => b.rate - a.rate)
    .slice(0, 5)
})

/* ---------------- 数据加载 ---------------- */

async function load() {
  loading.value = true
  try {
    const [ov, ap, act, rec] = await Promise.all([
      api.get<Overview>('/api/v1/admin/stats/overview'),
      api.get<{ items: AppealRow[] }>('/api/v1/admin/appeals', { status: 'PENDING', size: 5 }),
      api.get<{ items: SessionRow[] }>('/api/v1/admin/sessions', { status: 'ACTIVE', size: 5 }).catch(() => ({ items: [] })),
      api.get<{ items: SessionRow[] }>('/api/v1/admin/sessions', { size: 30 }).catch(() => ({ items: [] }))
    ])
    overview.value = ov
    appeals.value = ap.items ?? []
    activeSessions.value = act.items ?? []
    recentSessions.value = rec.items ?? []
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    loading.value = false
  }
}

function rate(value: number | undefined): string {
  return `${((value ?? 0) * 100).toFixed(1)}%`
}

onMounted(load)
</script>

<template>
  <div class="page" v-loading="loading">
    <div class="page-head">
      <h2>概览</h2>
      <el-button size="small" @click="load">刷新</el-button>
    </div>

    <!-- 进行中签到实时脉冲横幅 -->
    <div v-for="s in activeSessions" :key="s.id" class="live-banner">
      <div class="live-info">
        <span class="pulse-dot" />
        <strong>正在签到：{{ s.className || `班级 #${s.classId}` }} × {{ s.courseName || `课程 #${s.courseId}` }}</strong>
        <span class="live-sub">
          {{ s.title }} · 已到 {{ (s.presentCount || 0) + (s.lateCount || 0) }} / {{ s.expectedCount }} 人
        </span>
      </div>
      <el-button type="primary" size="small" :icon="VideoPlay" @click="router.push(`/sessions/${s.id}/live`)">
        进入投屏大屏
      </el-button>
    </div>

    <!-- 四大核心指标卡（支持点击带参下钻） -->
    <el-row :gutter="12">
      <el-col :xs="12" :sm="6" style="margin-bottom: 12px">
        <el-card shadow="never" class="metric clickable" @click="router.push('/sessions?today=1')">
          <div class="label">今日签到场次 <span class="drill">查看 ›</span></div>
          <div class="value">{{ overview.todaySessions }}</div>
        </el-card>
      </el-col>
      <el-col :xs="12" :sm="6" style="margin-bottom: 12px">
        <el-card shadow="never" class="metric clickable" @click="router.push('/attendance?today=1')">
          <div class="label">今日实到 / 应到 <span class="drill">明细 ›</span></div>
          <div class="value">
            {{ overview.todayPresent }}<span class="unit">/{{ overview.todayExpected }}</span>
          </div>
        </el-card>
      </el-col>
      <el-col :xs="12" :sm="6" style="margin-bottom: 12px">
        <el-card shadow="never" class="metric clickable" @click="router.push('/attendance?today=1&status=ABSENT')">
          <div class="label">今日出勤率 <span class="drill">查缺勤 ›</span></div>
          <div class="value">{{ rate(overview.todayRate) }}</div>
        </el-card>
      </el-col>
      <el-col :xs="12" :sm="6" style="margin-bottom: 12px">
        <el-card shadow="never" class="metric clickable" @click="router.push('/appeals')">
          <div class="label">待处理申诉 <span class="drill">去审批 ›</span></div>
          <div class="value" :class="{ warn: overview.pendingAppeals > 0 }">
            {{ overview.pendingAppeals }}
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="12">
      <el-col :xs="24" :md="14" style="margin-bottom: 12px">
        <el-card shadow="never">
          <template #header>
            <div class="card-head">
              <span>近 7 天出勤率趋势</span>
              <span v-if="hoveredPoint" class="hover-badge">
                {{ hoveredPoint.date }} · 出勤率 <b>{{ rate(hoveredPoint.rate) }}</b>
              </span>
              <span v-else-if="plotPoints.length" class="hint">悬浮数据点查看详情</span>
            </div>
          </template>
          <div v-if="plotPoints.length" class="chart-wrap">
            <svg :viewBox="`0 0 ${SVG_W} ${SVG_H}`" class="trend" @mouseleave="hoverIdx = null">
              <defs>
                <linearGradient id="trendAreaGrad" x1="0" y1="0" x2="0" y2="1">
                  <stop offset="0%" stop-color="#2f6feb" stop-opacity="0.24" />
                  <stop offset="100%" stop-color="#2f6feb" stop-opacity="0.0" />
                </linearGradient>
              </defs>

              <!-- Y 轴参考线 -->
              <g v-for="t in yTicks" :key="t.label">
                <line :x1="PAD.left" :y1="t.y" :x2="SVG_W - PAD.right" :y2="t.y" stroke="#ebeef5" stroke-dasharray="3 3" />
                <text :x="PAD.left - 6" :y="t.y + 4" text-anchor="end" class="svg-tick">{{ t.label }}</text>
              </g>

              <!-- 面积与折线（2 个及以上点时绘制） -->
              <path v-if="areaPath" :d="areaPath" fill="url(#trendAreaGrad)" />
              <path v-if="linePath" :d="linePath" fill="none" stroke="#2f6feb" stroke-width="2.5" stroke-linecap="round" />

              <!-- 单数据点辅助基准引导线 -->
              <line
                v-if="plotPoints.length === 1"
                :x1="plotPoints[0].x"
                :y1="plotPoints[0].y"
                :x2="plotPoints[0].x"
                :y2="PAD.top + PLOT_H"
                stroke="#b3d8ff"
                stroke-dasharray="3 3"
              />

              <!-- 悬浮竖线 -->
              <line
                v-if="hoveredPoint"
                :x1="hoveredPoint.x"
                :y1="PAD.top"
                :x2="hoveredPoint.x"
                :y2="PAD.top + PLOT_H"
                stroke="#93c5fd"
                stroke-width="1"
              />

              <!-- 数据点圆环 + X 轴日期（与点 X 坐标严格对齐，单点也不错位） -->
              <g v-for="(p, idx) in plotPoints" :key="p.date">
                <circle
                  :cx="p.x"
                  :cy="p.y"
                  :r="hoverIdx === idx ? 5.5 : 4"
                  fill="#ffffff"
                  stroke="#2f6feb"
                  stroke-width="2.5"
                />
                <text :x="p.x" :y="SVG_H - 6" text-anchor="middle" class="svg-tick">{{ p.shortDate }}</text>
                <rect
                  :x="p.x - Math.max(20, PLOT_W / Math.max(plotPoints.length, 2) / 2)"
                  :y="PAD.top - 8"
                  :width="Math.max(40, PLOT_W / Math.max(plotPoints.length, 2))"
                  :height="PLOT_H + 16"
                  fill="transparent"
                  style="cursor: pointer"
                  @mouseenter="hoverIdx = idx"
                />
              </g>
            </svg>
          </div>
          <el-empty v-else description="近 7 天还没有签到数据" :image-size="60" />
        </el-card>
      </el-col>

      <el-col :xs="24" :md="10" style="margin-bottom: 12px">
        <el-card shadow="never">
          <template #header>
            <div class="card-head">
              <span>近期考勤构成（近 {{ recentSessions.length }} 场）</span>
              <el-button link type="primary" @click="router.push('/attendance')">全部记录</el-button>
            </div>
          </template>
          <div v-if="statusSlices.sum > 0" class="donut-box">
            <svg viewBox="0 0 110 110" class="donut">
              <circle cx="55" cy="55" r="42" fill="none" stroke="#f0f2f5" stroke-width="14" />
              <circle
                v-for="s in statusSlices.items"
                :key="s.label"
                cx="55"
                cy="55"
                r="42"
                fill="none"
                :stroke="s.color"
                stroke-width="14"
                :stroke-dasharray="s.dash"
                :stroke-dashoffset="s.offset"
                transform="rotate(-90 55 55)"
              />
              <text x="55" y="53" text-anchor="middle" class="donut-num">{{ statusSlices.sum }}</text>
              <text x="55" y="68" text-anchor="middle" class="donut-sub">人次</text>
            </svg>
            <div class="donut-legend">
              <div v-for="s in statusSlices.items" :key="s.label" class="legend-row">
                <span class="swatch" :style="{ background: s.color }" />
                <span class="legend-name">{{ s.label }}</span>
                <strong>{{ s.count }}</strong>
                <span class="hint">({{ s.pct }})</span>
              </div>
            </div>
          </div>
          <el-empty v-else description="暂无场次统计" :image-size="60" />
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="12">
      <el-col :xs="24" :md="14" style="margin-bottom: 12px">
        <el-card shadow="never">
          <template #header>
            <div class="card-head">
              <span>班级出勤率排行</span>
              <el-button link type="primary" @click="router.push('/classes')">班级管理</el-button>
            </div>
          </template>
          <el-empty v-if="!classRanking.length" description="暂无班级考勤排行" :image-size="60" />
          <div
            v-for="c in classRanking"
            :key="c.classId"
            class="rank-row"
            @click="router.push(`/attendance?classId=${c.classId}`)"
          >
            <div class="rank-head">
              <span class="rank-name">{{ c.name }}</span>
              <span class="rank-val">{{ rate(c.rate) }} <span class="hint">({{ c.arrived }}/{{ c.expected }})</span></span>
            </div>
            <div class="rank-track">
              <div
                class="rank-bar"
                :style="{
                  width: `${Math.round(c.rate * 100)}%`,
                  background: c.rate >= 0.9 ? '#22c55e' : c.rate >= 0.75 ? '#2f6feb' : '#f59e0b'
                }"
              />
            </div>
          </div>
        </el-card>
      </el-col>

      <el-col :xs="24" :md="10" style="margin-bottom: 12px">
        <el-card shadow="never">
          <template #header>
            <div class="card-head">
              <span>待处理申诉</span>
              <el-button link type="primary" @click="router.push('/appeals')">去处理</el-button>
            </div>
          </template>
          <el-empty v-if="appeals.length === 0" description="没有待处理申诉" :image-size="60" />
          <div v-for="a in appeals" :key="a.id" class="appeal" @click="router.push('/appeals')">
            <div>
              <strong>{{ a.studentName || `学生 #${a.studentId}` }}</strong>
              <span class="hint" style="margin-left: 6px">{{ a.sessionTitle }}</span>
            </div>
            <div class="reason">{{ a.reason }}</div>
          </div>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<style scoped>
.live-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 10px 16px;
  margin-bottom: 12px;
  border-radius: 8px;
  background: linear-gradient(90deg, #ecf5ff, #f0f9eb);
  border: 1px solid #b3d8ff;
}
.live-info {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.live-sub {
  font-size: 13px;
  color: #606266;
}
.pulse-dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: #22c55e;
  box-shadow: 0 0 0 0 rgba(34, 197, 94, 0.7);
  animation: pulse 1.6s infinite;
}
@keyframes pulse {
  0% {
    box-shadow: 0 0 0 0 rgba(34, 197, 94, 0.6);
  }
  70% {
    box-shadow: 0 0 0 8px rgba(34, 197, 94, 0);
  }
  100% {
    box-shadow: 0 0 0 0 rgba(34, 197, 94, 0);
  }
}
.metric {
  transition: border-color 0.2s, transform 0.15s;
}
.metric:hover {
  border-color: #409eff;
  transform: translateY(-1px);
}
.metric .label {
  display: flex;
  justify-content: space-between;
  color: #909399;
  font-size: 12px;
}
.drill {
  color: #409eff;
  opacity: 0.75;
}
.metric .value {
  font-size: 26px;
  font-weight: 600;
  margin-top: 6px;
}
.metric .value.warn {
  color: #e6a23c;
}
.unit {
  font-size: 14px;
  color: #909399;
  font-weight: 400;
}
.clickable {
  cursor: pointer;
}
.chart-wrap {
  width: 100%;
}
.trend {
  width: 100%;
  height: 168px;
  display: block;
}
.svg-tick {
  font-size: 11px;
  fill: #909399;
}
.hover-badge {
  font-size: 12px;
  color: #2f6feb;
  background: #ecf5ff;
  padding: 2px 8px;
  border-radius: 999px;
}
.donut-box {
  display: flex;
  align-items: center;
  gap: 20px;
  min-height: 168px;
}
.donut {
  width: 132px;
  height: 132px;
  flex-shrink: 0;
}
.donut-num {
  font-size: 20px;
  font-weight: 700;
  fill: #303133;
}
.donut-sub {
  font-size: 11px;
  fill: #909399;
}
.donut-legend {
  display: flex;
  flex-direction: column;
  gap: 10px;
  flex: 1;
}
.legend-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}
.swatch {
  width: 10px;
  height: 10px;
  border-radius: 2px;
}
.legend-name {
  flex: 1;
  color: #606266;
}
.rank-row {
  padding: 8px 4px;
  cursor: pointer;
  border-radius: 6px;
}
.rank-row:hover {
  background: #f5f7fa;
}
.rank-head {
  display: flex;
  justify-content: space-between;
  font-size: 13px;
  margin-bottom: 5px;
}
.rank-name {
  font-weight: 500;
  color: #303133;
}
.rank-val {
  font-variant-numeric: tabular-nums;
  font-weight: 600;
}
.rank-track {
  height: 6px;
  border-radius: 999px;
  background: #ebeef5;
  overflow: hidden;
}
.rank-bar {
  height: 100%;
  border-radius: 999px;
  transition: width 0.3s ease;
}
.card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.appeal {
  border-bottom: 1px solid #f0f2f5;
  padding: 8px 4px;
  cursor: pointer;
}
.appeal:hover {
  background: #fafafa;
}
.appeal:last-child {
  border-bottom: none;
}
.reason {
  color: #606266;
  font-size: 12px;
  margin-top: 4px;
}
</style>
