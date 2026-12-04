<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, ApiError, messageOf } from '@/shared/api/client'
import type { ClassRow, CourseRow, SessionRow } from '@/shared/api/types'
import { currentPosition, GeoError, geoMessage, type GeoFix } from '@/shared/utils/geolocation'
import GeofenceMapPicker from './components/GeofenceMapPicker.vue'

const router = useRouter()
const step = ref(0)
const loading = ref(false)
const submitting = ref(false)
const classes = ref<ClassRow[]>([])
const courses = ref<CourseRow[]>([])
const keywordClass = ref('')
const keywordCourse = ref('')

const picked = reactive({
  classRow: null as ClassRow | null,
  courseRow: null as CourseRow | null,
  title: '',
  // el-input-number 清空时会回 undefined，声明成可空才能过类型检查；提交时再兜默认值
  durationMinutes: 90 as number | undefined,
  lateAfterSec: 300 as number | undefined,
  allowAppeal: true,
  // CR-030：默认强制位置校验。教师拿不到定位时必须显式关闭，
  // 不做「取不到就自动不校验」的静默降级。
  locationRequired: true,
  radiusM: 200 as number | undefined
})

// 教师锚点。null 表示还没取到（可能是没点、被拒绝、或浏览器不支持）
const anchor = ref<GeoFix | null>(null)
const anchorAt = ref('')
const locating = ref(false)
const anchorError = ref('')

const filteredClasses = computed(() => {
  const k = keywordClass.value.trim()
  return k ? classes.value.filter((c) => c.name.includes(k) || c.code.includes(k)) : classes.value
})
const filteredCourses = computed(() => {
  const k = keywordCourse.value.trim()
  return k ? courses.value.filter((c) => c.name.includes(k) || c.code.includes(k)) : courses.value
})

const lateLabel = computed(() => {
  const sec = picked.lateAfterSec ?? 0
  const m = Math.round(sec / 60)
  return m >= 1 ? `${m} 分钟` : `${sec} 秒`
})

/** 迟到阈值按分钟输入（后端仍按秒存）。 */
const lateMinutes = computed<number | undefined>({
  get: () => (picked.lateAfterSec == null ? undefined : Math.round(picked.lateAfterSec / 60)),
  set: (v) => {
    picked.lateAfterSec = v == null ? undefined : v * 60
  }
})
const LATE_PRESETS = [3, 5, 10, 15]

/* ---------------- 常用教室位置（仅存本机浏览器） ---------------- */

interface SavedRoom {
  name: string
  lat: number
  lng: number
  radiusM?: number
}
const ROOMS_KEY = 'gg.admin.rooms'
const rooms = ref<SavedRoom[]>([])
try {
  const raw = JSON.parse(localStorage.getItem(ROOMS_KEY) || '[]')
  if (Array.isArray(raw)) rooms.value = raw.filter((r) => r && typeof r.name === 'string')
} catch {
  rooms.value = []
}
function persistRooms() {
  try {
    localStorage.setItem(ROOMS_KEY, JSON.stringify(rooms.value))
  } catch {
    /* 隐私模式写不进去：本次会话内仍可用 */
  }
}
const anchorSource = ref<'live' | 'history' | 'room' | 'map'>('live')

async function saveRoom() {
  if (!anchor.value) return
  let name: string
  try {
    const { value } = await ElMessageBox.prompt('给这个位置起个名字，例如「第一教学楼 302」', '保存为常用教室', {
      inputValue: '',
      inputPattern: /\S+/,
      inputErrorMessage: '名称不能为空'
    })
    name = value.trim()
  } catch {
    return
  }
  const entry: SavedRoom = { name, lat: anchor.value.lat, lng: anchor.value.lng, radiusM: picked.radiusM }
  rooms.value = [entry, ...rooms.value.filter((r) => r.name !== name)].slice(0, 20)
  persistRooms()
  ElMessage.success('已保存')
}

function useRoom(r: SavedRoom) {
  // 常用教室坐标是教师当时在现场取到的 WGS84 定位
  anchor.value = { lat: r.lat, lng: r.lng, accuracyM: null, coordSystem: 'WGS84' }
  anchorAt.value = ''
  anchorError.value = ''
  anchorSource.value = 'room'
  if (r.radiusM) picked.radiusM = r.radiusM
}

function onMapPick(pt: { lat: number; lng: number }) {
  anchor.value = { lat: pt.lat, lng: pt.lng, accuracyM: null, coordSystem: 'WGS84' }
  anchorAt.value = ''
  anchorError.value = ''
  anchorSource.value = 'map'
}

function removeRoom(r: SavedRoom) {
  rooms.value = rooms.value.filter((x) => x !== r)
  persistRooms()
}

/* ---------------- 一键复开：最近的「班级 × 课程」 ---------------- */

const recent = ref<SessionRow[]>([])

async function loadRecent() {
  try {
    const data = await api.get<{ items: SessionRow[] }>('/api/v1/admin/sessions', { page: 1, size: 30 })
    const seen = new Set<string>()
    const list: SessionRow[] = []
    for (const s of data.items ?? []) {
      const key = `${s.classId}-${s.courseId}`
      if (seen.has(key)) continue
      seen.add(key)
      list.push(s)
      if (list.length >= 3) break
    }
    recent.value = list
  } catch {
    /* 只影响快捷卡片 */
  }
}

function minutesBetween(a: string, b: string): number | null {
  const ms = new Date(b).getTime() - new Date(a).getTime()
  return Number.isFinite(ms) && ms > 0 ? Math.round(ms / 60000) : null
}

function reopen(s: SessionRow) {
  const cls = classes.value.find((c) => c.id === s.classId)
  const crs = courses.value.find((c) => c.id === s.courseId)
  if (!cls || !crs) {
    ElMessage.warning('该班级或课程已归档或不在你的授权范围内，无法复开')
    return
  }
  picked.classRow = cls
  picked.courseRow = crs
  picked.title = ''
  picked.title = autoTitle()
  const dur = minutesBetween(s.startAt, s.endAt)
  if (dur) picked.durationMinutes = Math.min(240, Math.max(1, dur))
  picked.lateAfterSec = s.lateAfterSec
  picked.allowAppeal = s.allowAppeal
  picked.locationRequired = s.locationRequired ?? true
  if (s.radiusM) picked.radiusM = s.radiusM
  if (s.anchorLat != null && s.anchorLng != null) {
    anchor.value = { lat: s.anchorLat, lng: s.anchorLng, accuracyM: null, coordSystem: 'WGS84' }
    anchorAt.value = ''
    anchorError.value = ''
    anchorSource.value = 'history'
  } else {
    anchor.value = null
  }
  toConfirm()
}

const anchorLabel = computed(() => {
  if (!anchor.value) return ''
  const a = anchor.value.accuracyM
  const src = { live: '', history: '沿用上次场次位置 · ', room: '常用教室位置 · ', map: '地图选点 · ' }[anchorSource.value]
  return `${src}${anchor.value.lat.toFixed(5)}, ${anchor.value.lng.toFixed(5)}`
    + (a == null ? '' : ` · 精度约 ${a} 米`)
})

/** 取教师当前位置作为围栏圆心。失败不抛：UI 要区分「没取」和「取不到」。 */
async function captureAnchor() {
  locating.value = true
  anchorError.value = ''
  try {
    anchor.value = await currentPosition(12_000)
    anchorAt.value = new Date().toLocaleTimeString()
    anchorSource.value = 'live'
  } catch (err) {
    anchor.value = null
    anchorError.value = err instanceof GeoError ? geoMessage(err.reason) : '暂时无法获取位置'
  } finally {
    locating.value = false
  }
}

/** 进入确认页时自动取一次锚点：发起前最后一次能拿到「圆心」的时机 */
function toConfirm() {
  step.value = 3
  if (picked.locationRequired && !anchor.value) void captureAnchor()
}

async function loadOrg() {
  loading.value = true
  try {
    const [cls, crs] = await Promise.all([
      api.get<{ items: ClassRow[] }>('/api/v1/admin/classes', { size: 200, status: 'ACTIVE' }),
      api.get<{ items: CourseRow[] }>('/api/v1/admin/courses', { size: 200, status: 'ACTIVE' })
    ])
    classes.value = cls.items ?? []
    courses.value = crs.items ?? []
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    loading.value = false
  }
}

function pickClass(c: ClassRow) {
  picked.classRow = c
  // 标题默认「课程 + 日期」，用户可改；换课程时若没手改过就跟着变
  if (!picked.title || picked.title === autoTitle()) picked.title = autoTitle(c)
  step.value = 1
}

function pickCourse(c: CourseRow) {
  picked.courseRow = c
  if (!picked.title || picked.title === autoTitle()) picked.title = autoTitle()
  step.value = 2
}

function autoTitle(cls = picked.classRow) {
  const today = new Date()
  const d = `${today.getMonth() + 1}月${today.getDate()}日`
  return picked.courseRow ? `${picked.courseRow.name} · ${d}` : `${cls?.name ?? ''} 签到 · ${d}`
}

async function submit() {
  if (!picked.classRow || !picked.courseRow) {
    ElMessage.warning('班级与课程都必须选')
    return
  }
  if (!picked.title.trim()) {
    ElMessage.warning('请填写场次标题')
    return
  }
  if (picked.locationRequired && !anchor.value) {
    ElMessage.warning('本场开启了位置校验，但还没拿到你的当前位置')
    step.value = 2
    return
  }
  submitting.value = true
  try {
    const created = await api.post<SessionRow>('/api/v1/admin/sessions', {
      classId: picked.classRow.id,
      courseId: picked.courseRow.id,
      title: picked.title.trim(),
      durationMinutes: picked.durationMinutes ?? 90,
      lateAfterSec: picked.lateAfterSec ?? 300,
      allowAppeal: picked.allowAppeal,
      locationRequired: picked.locationRequired,
      radiusM: picked.radiusM ?? 200,
      location: anchor.value
        ? {
            lat: anchor.value.lat,
            lng: anchor.value.lng,
            accuracyM: anchor.value.accuracyM,
            coordSystem: anchor.value.coordSystem
          }
        : undefined
    })
    ElMessage.success(`已发起，应到 ${created.expectedCount} 人`)
    router.replace(`/sessions/${created.id}/live`)
  } catch (err) {
    if (err instanceof ApiError && err.code === 'FA-2006') {
      ElMessage.error(
        `未授权：${picked.classRow.name} × ${picked.courseRow.name}。请让管理员为你在「教师与授权」中同时授权该班级与该课程。`
      )
    } else {
      ElMessage.error(messageOf(err))
    }
  } finally {
    submitting.value = false
  }
}

onMounted(async () => {
  await loadOrg()
  void loadRecent()
})
</script>

<template>
  <div class="page">
    <div class="page-head">
      <h2>发起签到</h2>
      <el-button @click="router.push('/sessions')">返回列表</el-button>
    </div>

    <el-card shadow="never" v-loading="loading">
      <el-steps :active="step" align-center finish-status="success" style="margin-bottom: 24px">
        <el-step title="选班级" description="决定应到名单" />
        <el-step title="选课程" description="仅用于统计口径" />
        <el-step title="设参数" description="时长 / 迟到阈值" />
        <el-step title="确认发起" description="大字核对" />
      </el-steps>

      <!-- 1. 班级 -->
      <div v-show="step === 0" class="step-body">
        <div v-if="recent.length" class="recent">
          <span class="recent-label">一键复开</span>
          <div v-for="s in recent" :key="s.id" class="recent-card" @click="reopen(s)">
            <div class="recent-main">{{ s.className || `班级 #${s.classId}` }} × {{ s.courseName || `课程 #${s.courseId}` }}</div>
            <div class="recent-sub">
              {{ minutesBetween(s.startAt, s.endAt) ?? '—' }} 分钟 · 迟到 {{ Math.round(s.lateAfterSec / 60) }} 分钟
              <template v-if="s.locationRequired"> · 含位置</template>
            </div>
          </div>
        </div>
        <el-input v-model="keywordClass" placeholder="搜索班级名称或班级码" clearable style="width: 280px" />
        <el-empty v-if="!filteredClasses.length" description="没有可选班级，先到「班级管理」建班" />
        <div class="cards">
          <div v-for="c in filteredClasses" :key="c.id" class="pick-card" @click="pickClass(c)">
            <div class="big">{{ c.name }}</div>
            <div class="meta">
              <span>{{ c.code }}</span>
              <span v-if="c.grade">· {{ c.grade }} 级</span>
              <span v-if="c.major">· {{ c.major }}</span>
            </div>
            <div class="count">当前在读 <b>{{ c.studentCount }}</b> 人</div>
          </div>
        </div>
      </div>

      <!-- 2. 课程 -->
      <div v-show="step === 1" class="step-body">
        <div class="picked-bar">
          已选班级：<b>{{ picked.classRow?.name }}</b>
          <el-button link type="primary" @click="step = 0">重选</el-button>
        </div>
        <el-input v-model="keywordCourse" placeholder="搜索课程名称或编码" clearable style="width: 280px" />
        <el-empty v-if="!filteredCourses.length" description="没有可选课程，先到「课程管理」建课" />
        <div class="cards">
          <div v-for="c in filteredCourses" :key="c.id" class="pick-card" @click="pickCourse(c)">
            <div class="big">{{ c.name }}</div>
            <div class="meta">
              <span>{{ c.code }}</span>
              <span v-if="c.semester">· {{ c.semester }}</span>
            </div>
          </div>
        </div>
        <div class="tip">课程只影响统计口径，不影响应到名单 —— 应到名单始终来自所选班级的在读学生。</div>
      </div>

      <!-- 3. 参数 -->
      <div v-show="step === 2" class="step-body">
        <div class="picked-bar">
          <b>{{ picked.classRow?.name }}</b> × <b>{{ picked.courseRow?.name }}</b>
          <el-button link type="primary" @click="step = 0">重选</el-button>
        </div>
        <el-form label-width="110px" style="max-width: 660px">
          <el-form-item label="场次标题">
            <el-input v-model="picked.title" maxlength="120" show-word-limit />
          </el-form-item>
          <el-form-item label="签到时长">
            <el-input-number v-model="picked.durationMinutes" :min="1" :max="240" :step="10" />
            <span class="unit">分钟</span>
          </el-form-item>
          <el-form-item label="迟到阈值">
            <el-input-number v-model="lateMinutes" :min="0" :max="120" :step="1" />
            <span class="unit">分钟 · 开始 {{ lateLabel }}后签到记为迟到</span>
            <div class="chips">
              <el-check-tag
                v-for="m in LATE_PRESETS"
                :key="m"
                :checked="lateMinutes === m"
                @change="lateMinutes = m"
              >
                {{ m }} 分钟
              </el-check-tag>
            </div>
          </el-form-item>
          <el-form-item label="允许申诉">
            <el-switch v-model="picked.allowAppeal" />
            <span class="unit">关闭后学生无法对本次失败记录发起申诉</span>
          </el-form-item>
          <el-form-item label="位置校验">
            <el-switch v-model="picked.locationRequired" />
            <span class="unit">开启后，学生必须在你附近才能签到</span>
          </el-form-item>
          <template v-if="picked.locationRequired">
            <el-form-item label="签到半径">
              <el-input-number v-model="picked.radiusM" :min="20" :max="1000" :step="50" />
              <span class="unit">米 · 教学楼内建议 200 米（GPS 误差通常 10~50 米）</span>
            </el-form-item>
            <el-form-item label="当前位置">
              <div class="anchor-box">
                <div>
                  <el-button :loading="locating" @click="captureAnchor">
                    {{ anchor ? '重新获取' : '获取当前位置' }}
                  </el-button>
                  <span v-if="anchor" class="unit">
                    {{ anchorLabel }}<template v-if="anchorAt"> · {{ anchorAt }}</template>
                  </span>
                  <span v-else class="unit">未获取 —— 可点击下方地图直接选点，或选用常用教室</span>
                </div>
                <GeofenceMapPicker
                  :lat="anchor?.lat ?? null"
                  :lng="anchor?.lng ?? null"
                  :radius-m="picked.radiusM ?? 200"
                  @pick="onMapPick"
                />
                <div class="rooms">
                  <span class="unit-label">常用教室</span>
                  <el-tag
                    v-for="r in rooms"
                    :key="r.name"
                    class="room"
                    effect="plain"
                    closable
                    @click="useRoom(r)"
                    @close="removeRoom(r)"
                  >
                    {{ r.name }}
                  </el-tag>
                  <el-button v-if="anchor && anchorSource !== 'room'" link type="primary" @click="saveRoom">
                    保存当前位置为常用教室
                  </el-button>
                  <span v-if="!rooms.length && !anchor" class="unit">获取位置后可保存，下次一键选用</span>
                </div>
                <el-alert
                  v-if="anchorError"
                  type="error"
                  :closable="false"
                  show-icon
                  :title="anchorError"
                />
              </div>
            </el-form-item>
          </template>
        </el-form>
        <el-button type="primary" @click="toConfirm">下一步</el-button>
      </div>

      <!-- 4. 大字确认 -->
      <div v-show="step === 3" class="step-body">
        <div class="confirm">
          <div class="confirm-class">{{ picked.classRow?.name }}</div>
          <div class="times">×</div>
          <div class="confirm-course">{{ picked.courseRow?.name }}</div>
        </div>
        <el-descriptions :column="2" border style="margin: 20px auto; max-width: 720px">
          <el-descriptions-item label="场次标题">{{ picked.title }}</el-descriptions-item>
          <el-descriptions-item label="应到人数">
            约 {{ picked.classRow?.studentCount }} 人（创建时快照该班在读学生，另含经课程跨班授权的学生）
          </el-descriptions-item>
          <el-descriptions-item label="签到时长">{{ picked.durationMinutes ?? 90 }} 分钟</el-descriptions-item>
          <el-descriptions-item label="迟到阈值">{{ lateLabel }}</el-descriptions-item>
          <el-descriptions-item label="允许申诉">{{ picked.allowAppeal ? '是' : '否' }}</el-descriptions-item>
          <el-descriptions-item label="位置校验">
            <template v-if="picked.locationRequired">
              开启 · 半径 {{ picked.radiusM ?? 200 }} 米<template v-if="anchor"> · {{ anchorLabel }}</template>
              <el-button link type="primary" :loading="locating" @click="captureAnchor">重新定位</el-button>
            </template>
            <template v-else>关闭（学生位置仅记录，不拦截）</template>
          </el-descriptions-item>
          <el-descriptions-item label="班级负责人">{{ picked.classRow?.ownerTeacherName || '—' }}</el-descriptions-item>
        </el-descriptions>
        <el-alert type="warning" :closable="false" show-icon style="max-width: 720px; margin: 0 auto 18px">
          请核对「班级 × 课程」是否选反 —— 应到名单由班级决定，签到率统计由课程归类，两者不能互换。
        </el-alert>
        <div style="text-align: center">
          <el-button @click="step = 2">上一步</el-button>
          <el-button type="primary" size="large" :loading="submitting" @click="submit">
            确认发起签到
          </el-button>
        </div>
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.step-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.anchor-box {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.cards {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
  gap: 12px;
}
.pick-card {
  border: 1px solid #e4e7ed;
  border-radius: 8px;
  padding: 14px 16px;
  cursor: pointer;
  transition: border-color 0.2s, box-shadow 0.2s;
}
.pick-card:hover {
  border-color: #409eff;
  box-shadow: 0 2px 10px rgba(64, 158, 255, 0.16);
}
.big {
  font-size: 17px;
  font-weight: 600;
  color: #303133;
}
.meta {
  margin-top: 6px;
  font-size: 12px;
  color: #909399;
}
.count {
  margin-top: 8px;
  font-size: 13px;
  color: #606266;
}
.picked-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  color: #606266;
}
.confirm {
  text-align: center;
  line-height: 1.25;
}
.confirm-class,
.confirm-course {
  font-size: 34px;
  font-weight: 700;
  letter-spacing: 1px;
  color: #303133;
}
.confirm-course {
  color: #409eff;
}
.times {
  font-size: 22px;
  color: #c0c4cc;
  margin: 6px 0;
}
.tip {
  font-size: 12px;
  color: #909399;
}
.recent {
  display: flex;
  align-items: stretch;
  gap: 10px;
  flex-wrap: wrap;
}
.recent-label {
  align-self: center;
  font-size: 13px;
  color: #606266;
}
.recent-card {
  border: 1px dashed #b3d8ff;
  background: #ecf5ff;
  border-radius: 8px;
  padding: 8px 14px;
  cursor: pointer;
  transition: box-shadow 0.2s;
}
.recent-card:hover {
  box-shadow: 0 2px 10px rgba(64, 158, 255, 0.25);
}
.recent-main {
  font-size: 14px;
  font-weight: 600;
  color: #303133;
}
.recent-sub {
  font-size: 12px;
  color: #909399;
  margin-top: 2px;
}
.chips {
  display: flex;
  gap: 6px;
  margin-left: 10px;
}
.rooms {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.unit-label {
  font-size: 12px;
  color: #606266;
}
.room {
  cursor: pointer;
}
.unit {
  margin-left: 10px;
  font-size: 12px;
  color: #909399;
}
</style>
