<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, messageOf } from '@/shared/api/client'
import { refreshPending } from '@/shared/store/pending'
import type { AppealRow, AttendanceRow, ClassRow, CourseRow } from '@/shared/api/types'

const loading = ref(false)
const rows = ref<AppealRow[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const classes = ref<ClassRow[]>([])
const courses = ref<CourseRow[]>([])
const selected = ref<AppealRow[]>([])
const batchSaving = ref(false)
const query = reactive({
  status: 'PENDING',
  classId: undefined as number | undefined,
  courseId: undefined as number | undefined
})

const statusLabel: Record<string, string> = {
  PENDING: '待处理',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  WITHDRAWN: '已撤回'
}
type TagType = 'success' | 'warning' | 'danger' | 'info' | 'primary'
const statusType: Record<string, TagType> = {
  PENDING: 'warning',
  APPROVED: 'success',
  REJECTED: 'danger',
  WITHDRAWN: 'info'
}
const gateLabel: Record<string, string> = {
  liveness: '活体未过',
  identity: '身份不符',
  action_count: '动作未完成',
  multi_face: '画面多人',
  no_face: '未检测到人脸',
  match: '比对不通过'
}

async function load() {
  loading.value = true
  try {
    const data = await api.get<{ items: AppealRow[]; total: number }>('/api/v1/admin/appeals', {
      page: page.value,
      size: size.value,
      status: query.status,
      classId: query.classId,
      courseId: query.courseId
    })
    rows.value = data.items ?? []
    total.value = data.total ?? 0
    selected.value = []
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    loading.value = false
  }
}

async function loadOrg() {
  try {
    const [cls, crs] = await Promise.all([
      api.get<{ items: ClassRow[] }>('/api/v1/admin/classes', { size: 200 }),
      api.get<{ items: CourseRow[] }>('/api/v1/admin/courses', { size: 200 })
    ])
    classes.value = cls.items ?? []
    courses.value = crs.items ?? []
  } catch {
    /* 只影响筛选 */
  }
}

/* ---------------- 单条处理（含关联考勤比对分/活体分查询 & 凭证大图预览） ---------------- */

const handle = reactive({
  open: false,
  row: null as AppealRow | null,
  att: null as AttendanceRow | null,
  attLoading: false,
  approved: true,
  reply: '',
  saving: false
})
const pendingCount = computed(() => rows.value.filter((r) => r.status === 'PENDING').length)

const quickReplies = computed(() =>
  handle.approved
    ? [
        '已核实你当时在现场且身份无误，本次记为已签到。',
        '已查验课堂现场凭证，确认本人出勤，予以通过。',
        '经核实受教室光线影响导致误拒，本次补记为已签到。'
      ]
    : [
        '经核查比对记录，本次签到确为本人未通过且无有效在场证明，维持原记录。',
        '提交的申诉凭证无法证明课堂在场，请补充有效假条或现场证明。',
        '超过课程允许的补签核验范围，本次申诉不予通过。'
      ]
)

async function openHandle(row: AppealRow) {
  handle.row = row
  handle.att = null
  handle.approved = true
  handle.reply = ''
  handle.open = true
  // 拉取该场次下该学生的考勤明细，补齐比对分 / 活体分参考
  handle.attLoading = true
  try {
    const kw = row.studentNo || row.studentName || ''
    const data = await api.get<{ items: AttendanceRow[] }>('/api/v1/admin/attendance', {
      sessionId: row.sessionId,
      studentKeyword: kw,
      size: 20
    })
    handle.att =
      (data.items ?? []).find((a) => a.id === row.attendanceId || a.studentId === row.studentId) ?? null
  } catch {
    handle.att = null
  } finally {
    handle.attLoading = false
  }
}

async function submit() {
  if (!handle.row) return
  if (handle.reply.trim().length < 2) {
    ElMessage.warning('无论通过还是驳回都必须给理由，至少 2 个字')
    return
  }
  handle.saving = true
  try {
    const updated = await api.post<AppealRow>(`/api/v1/admin/appeals/${handle.row.id}/handle`, {
      approved: handle.approved,
      reply: handle.reply.trim()
    })
    handle.row.status = updated.status
    handle.row.reply = updated.reply
    handle.open = false
    ElMessage.success(handle.approved ? '已通过，考勤已改为已签到' : '已驳回')
    await load()
    void refreshPending()
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    handle.saving = false
  }
}

/* ---------------- 批量审批 ---------------- */

function canSelect(row: AppealRow) {
  return row.status === 'PENDING'
}

async function batchHandle(approved: boolean) {
  if (!selected.value.length) return
  let reply = ''
  try {
    const { value } = await ElMessageBox.prompt(
      `即将批量${approved ? '通过' : '驳回'} ${selected.value.length} 条申诉，请填写统一批复说明（至少 2 个字）：`,
      approved ? '批量通过申诉' : '批量驳回申诉',
      {
        inputValue: approved
          ? '已核实当时在场，批量予以通过并记为已签到。'
          : '经核查比对记录与凭证不符，维持原考勤记录。',
        inputValidator: (v) => ((v || '').trim().length >= 2 ? true : '批复说明至少 2 个字'),
        confirmButtonText: approved ? '确认批量通过' : '确认批量驳回',
        type: approved ? 'info' : 'warning'
      }
    )
    reply = value.trim()
  } catch {
    return
  }
  batchSaving.value = true
  let ok = 0
  let fail = 0
  for (const row of selected.value) {
    try {
      await api.post(`/api/v1/admin/appeals/${row.id}/handle`, { approved, reply })
      ok += 1
    } catch {
      fail += 1
    }
  }
  batchSaving.value = false
  if (fail) ElMessage.warning(`已完成：成功 ${ok} 条，失败 ${fail} 条`)
  else ElMessage.success(`已批量${approved ? '通过' : '驳回'} ${ok} 条申诉`)
  await load()
  void refreshPending()
}

function fmt(t?: string) {
  return (t || '').replace('T', ' ').slice(0, 19) || '—'
}

function search() {
  page.value = 1
  return load()
}

onMounted(() => {
  load()
  loadOrg()
})
</script>

<template>
  <div class="page">
    <div class="page-head">
      <h2>申诉处理<span v-if="pendingCount" class="badge">{{ pendingCount }} 待处理</span></h2>
      <div v-if="selected.length" class="batch-ops">
        <span class="hint">已选 {{ selected.length }} 条</span>
        <el-button size="small" type="success" :loading="batchSaving" @click="batchHandle(true)">批量通过</el-button>
        <el-button size="small" type="danger" plain :loading="batchSaving" @click="batchHandle(false)">批量驳回</el-button>
      </div>
    </div>

    <el-card shadow="never">
      <div class="filters">
        <el-radio-group v-model="query.status" @change="search">
          <el-radio-button value="PENDING">待处理</el-radio-button>
          <el-radio-button value="APPROVED">已通过</el-radio-button>
          <el-radio-button value="REJECTED">已驳回</el-radio-button>
          <el-radio-button value="">全部</el-radio-button>
        </el-radio-group>
        <el-select v-model="query.classId" clearable filterable placeholder="全部班级" style="width: 170px" @change="search">
          <el-option v-for="c in classes" :key="c.id" :label="c.name" :value="c.id" />
        </el-select>
        <el-select v-model="query.courseId" clearable filterable placeholder="全部课程" style="width: 170px" @change="search">
          <el-option v-for="c in courses" :key="c.id" :label="c.name" :value="c.id" />
        </el-select>
      </div>

      <el-table :data="rows" v-loading="loading" @selection-change="(v: AppealRow[]) => (selected = v)">
        <el-table-column type="selection" width="44" :selectable="canSelect" />
        <el-table-column label="学生" width="150">
          <template #default="{ row }">
            <div>{{ row.studentName || '—' }}</div>
            <div class="sub">{{ row.studentNo || '' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="班级 / 课程" min-width="190">
          <template #default="{ row }">
            <div>{{ row.className || '—' }}</div>
            <div class="sub">{{ row.courseName || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="sessionTitle" label="场次" min-width="140">
          <template #default="{ row }">{{ row.sessionTitle || `#${row.sessionId}` }}</template>
        </el-table-column>
        <el-table-column label="原失败门禁" width="120">
          <template #default="{ row }">
            <el-tag v-if="row.rejectGate" size="small" type="danger">
              {{ gateLabel[row.rejectGate] || row.rejectGate }}
            </el-tag>
            <span v-else class="sub">—</span>
          </template>
        </el-table-column>
        <el-table-column prop="reason" label="申诉理由" min-width="200" show-overflow-tooltip />
        <el-table-column label="凭证" width="90">
          <template #default="{ row }">
            <el-image
              v-if="row.evidenceUrl"
              :src="row.evidenceUrl"
              :preview-src-list="[row.evidenceUrl]"
              preview-teleported
              fit="cover"
              class="thumb"
            />
            <span v-else class="sub">—</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="statusType[row.status]">{{ statusLabel[row.status] }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="提交时间" width="170">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.status === 'PENDING'" link type="primary" @click="openHandle(row)">处理</el-button>
            <el-button v-else link type="primary" @click="openHandle(row)">查看</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty :description="query.status === 'PENDING' ? '没有待处理的申诉' : '没有符合条件的申诉'" />
        </template>
      </el-table>

      <el-pagination
        v-model:current-page="page"
        v-model:page-size="size"
        :page-sizes="[10, 20, 50, 100]"
        :total="total"
        layout="total, sizes, prev, pager, next"
        style="margin-top: 12px; justify-content: flex-end"
        @current-change="load"
        @size-change="search"
      />
    </el-card>

    <el-dialog v-model="handle.open" :title="handle.row?.status === 'PENDING' ? '处理申诉' : '申诉详情'" width="560px">
      <el-descriptions :column="2" border size="small" v-loading="handle.attLoading">
        <el-descriptions-item label="学生">
          {{ handle.row?.studentName }}（{{ handle.row?.studentNo }}）
        </el-descriptions-item>
        <el-descriptions-item label="原失败门禁">
          <el-tag v-if="handle.row?.rejectGate || handle.att?.rejectGate" size="small" type="danger">
            {{
              gateLabel[handle.row?.rejectGate || handle.att?.rejectGate || ''] ||
              handle.row?.rejectGate ||
              handle.att?.rejectGate
            }}
          </el-tag>
          <span v-else class="sub">—</span>
        </el-descriptions-item>
        <el-descriptions-item label="比对分">
          <span v-if="handle.att?.similarity != null" class="mono">{{ handle.att.similarity.toFixed(3) }}</span>
          <span v-else class="sub">—</span>
        </el-descriptions-item>
        <el-descriptions-item label="活体中位数">
          <span v-if="handle.att?.livenessMedian != null" class="mono">{{ handle.att.livenessMedian.toFixed(2) }}</span>
          <span v-else class="sub">—</span>
        </el-descriptions-item>
        <el-descriptions-item label="场次" :span="2">
          {{ handle.row?.sessionTitle }} · {{ handle.row?.className }} / {{ handle.row?.courseName }}
        </el-descriptions-item>
        <el-descriptions-item label="申诉理由" :span="2">{{ handle.row?.reason }}</el-descriptions-item>
        <el-descriptions-item v-if="handle.row?.evidenceUrl" label="申诉凭证" :span="2">
          <div class="evidence-box">
            <el-image
              :src="handle.row.evidenceUrl"
              :preview-src-list="[handle.row.evidenceUrl]"
              preview-teleported
              fit="contain"
              class="evidence-img"
            />
            <span class="sub">点击图片可放大预览</span>
          </div>
        </el-descriptions-item>
        <el-descriptions-item v-if="handle.row?.reply" label="已有回复" :span="2">
          {{ handle.row.reply }}
        </el-descriptions-item>
      </el-descriptions>

      <template v-if="handle.row?.status === 'PENDING'">
        <el-form label-width="80px" style="margin-top: 16px">
          <el-form-item label="结论">
            <el-radio-group v-model="handle.approved">
              <el-radio :value="true">通过（记为已签到）</el-radio>
              <el-radio :value="false">驳回</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="快捷短语">
            <div class="quick-tags">
              <el-tag
                v-for="phrase in quickReplies"
                :key="phrase"
                effect="plain"
                class="phrase"
                @click="handle.reply = phrase"
              >
                {{ phrase }}
              </el-tag>
            </div>
          </el-form-item>
          <el-form-item label="回复学生">
            <el-input v-model="handle.reply" type="textarea" :rows="3" maxlength="500" show-word-limit />
          </el-form-item>
        </el-form>
        <p class="tip">通过后考勤状态在同一事务内改为已签到，学生会收到结果。</p>
      </template>

      <template #footer>
        <el-button @click="handle.open = false">关闭</el-button>
        <el-button
          v-if="handle.row?.status === 'PENDING'"
          type="primary"
          :loading="handle.saving"
          @click="submit"
        >
          {{ handle.approved ? '通过申诉' : '驳回申诉' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.filters {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}
.batch-ops {
  display: flex;
  align-items: center;
  gap: 8px;
}
.sub {
  font-size: 12px;
  color: #909399;
}
.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}
.tip {
  font-size: 12px;
  color: #909399;
}
.badge {
  margin-left: 10px;
  font-size: 12px;
  font-weight: 500;
  color: #e6a23c;
}
.thumb {
  width: 40px;
  height: 40px;
  border-radius: 4px;
  border: 1px solid #ebeef5;
  cursor: zoom-in;
}
.evidence-box {
  display: flex;
  align-items: center;
  gap: 12px;
}
.evidence-img {
  width: 120px;
  height: 84px;
  border-radius: 6px;
  border: 1px solid #ebeef5;
  background: #f5f7fa;
  cursor: zoom-in;
}
.quick-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.phrase {
  cursor: pointer;
  height: auto;
  padding: 4px 8px;
  white-space: normal;
  line-height: 1.4;
}
.phrase:hover {
  border-color: #409eff;
  color: #409eff;
}
</style>
