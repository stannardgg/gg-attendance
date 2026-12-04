<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, messageOf } from '@/shared/api/client'
import { ADMIN_EVENTS, onAdminChange } from '@/shared/live/adminLive'
import { refreshPending } from '@/shared/store/pending'
import type { ClassRow, StudentRow } from '@/shared/api/types'
import FaceReviewDialog from './components/FaceReviewDialog.vue'
import StudentFormDialog from './components/StudentFormDialog.vue'
import StudentImportDialog from './components/StudentImportDialog.vue'
import StudentPasswordRequestTab from './components/StudentPasswordRequestTab.vue'

const route = useRoute()
const loading = ref(false)
const rows = ref<StudentRow[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const classes = ref<ClassRow[]>([])
const tab = ref<'students' | 'requests'>('students')
const pendingCount = ref(0)
const reqTabRef = ref<InstanceType<typeof StudentPasswordRequestTab> | null>(null)

const query = reactive({
  classId: undefined as number | undefined,
  keyword: '',
  status: '',
  faceStatus: '',
  activated: '' as '' | 'true' | 'false'
})

const gradeLabel = computed(() => {
  const c = classes.value.find((x) => x.id === query.classId)
  return c ? `${c.name}（${c.code}）` : ''
})

const defaultImportCode = computed(
  () => classes.value.find((c) => c.id === query.classId)?.code ?? ''
)

const faceLabel: Record<string, string> = {
  NONE: '未采集',
  PENDING_REVIEW: '待审核',
  ACTIVE: '已通过',
  REJECTED: '已驳回'
}
type TagType = 'success' | 'warning' | 'danger' | 'info' | 'primary'
const faceTag: Record<string, TagType> = {
  NONE: 'info',
  PENDING_REVIEW: 'warning',
  ACTIVE: 'success',
  REJECTED: 'danger'
}

/* ---------------- 列表（兼容人脸状态 / 激活状态精确过滤） ---------------- */

async function load() {
  loading.value = true
  try {
    const needClientFilter = Boolean(query.faceStatus || query.activated)
    if (!needClientFilter) {
      const data = await api.get<{ items: StudentRow[]; total: number }>('/api/v1/admin/students', {
        page: page.value,
        size: size.value,
        classId: query.classId,
        keyword: query.keyword,
        status: query.status
      })
      rows.value = data.items ?? []
      total.value = data.total ?? 0
    } else {
      // 后端 /admin/students 暂未接收 faceStatus/activated 参数：按分页上限拉齐后在前端过滤切页
      const first = await api.get<{ items: StudentRow[]; total: number }>('/api/v1/admin/students', {
        page: 1,
        size: 100,
        classId: query.classId,
        keyword: query.keyword,
        status: query.status
      })
      let all = first.items ?? []
      const pages = Math.min(10, Math.ceil((first.total ?? 0) / 100))
      for (let p = 2; p <= pages; p++) {
        const more = await api.get<{ items: StudentRow[] }>('/api/v1/admin/students', {
          page: p,
          size: 100,
          classId: query.classId,
          keyword: query.keyword,
          status: query.status
        })
        all = all.concat(more.items ?? [])
      }
      const matched = all.filter((r) => {
        if (query.faceStatus && r.faceStatus !== query.faceStatus) return false
        if (query.activated === 'true' && !r.activated) return false
        if (query.activated === 'false' && r.activated) return false
        return true
      })
      total.value = matched.length
      const start = (page.value - 1) * size.value
      rows.value = matched.slice(start, start + size.value)
    }
    selectedFaces.value = []
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    loading.value = false
  }
}

async function loadClasses() {
  try {
    const data = await api.get<{ items: ClassRow[] }>('/api/v1/admin/classes', { size: 200, status: 'ACTIVE' })
    classes.value = data.items ?? []
  } catch {
    classes.value = []
  }
}

function search() {
  page.value = 1
  return load()
}

/* ---------------- 弹窗与操作 ---------------- */

const formDlg = reactive({ open: false, editing: null as StudentRow | null })
const importOpen = ref(false)
const faceDlg = reactive({ open: false, row: null as StudentRow | null })
const highlightId = ref<number | null>(null)

function rowClass({ row }: { row: StudentRow }) {
  return row.id === highlightId.value ? 'hl' : ''
}

function openCreate() {
  formDlg.editing = null
  formDlg.open = true
}
function openEdit(row: StudentRow) {
  formDlg.editing = row
  formDlg.open = true
}
async function onSaved(id: number) {
  highlightId.value = id
  await load()
  window.setTimeout(() => (highlightId.value = null), 2000)
}
function openFace(row: StudentRow) {
  faceDlg.row = row
  faceDlg.open = true
}

async function remove(row: StudentRow) {
  try {
    await ElMessageBox.confirm(
      `确定删除「${row.name}」吗？已有考勤记录的学生会转为归档（ARCHIVED），历史记录保留。`,
      '删除学生',
      { type: 'warning' }
    )
  } catch {
    return
  }
  try {
    const result = await api.del<{ id: number; archived: boolean }>(`/api/v1/admin/students/${row.id}`)
    ElMessage.success(result.archived ? '该学生已有考勤记录，已转为归档' : '已删除')
    await load()
  } catch (err) {
    ElMessage.error(messageOf(err))
  }
}

/* ---------------- 批量人脸审核 ---------------- */

const selectedFaces = ref<StudentRow[]>([])
const batchFaceSaving = ref(false)

async function batchReviewFace(approved: boolean) {
  if (!selectedFaces.value.length) return
  let rejectReason: string | undefined
  if (approved) {
    try {
      await ElMessageBox.confirm(
        `确认批量通过已选 ${selectedFaces.value.length} 名学生的人脸特征采集吗？通过后其向量立即进入在线比对库。`,
        '批量通过人脸审核',
        { type: 'info', confirmButtonText: '确认通过' }
      )
    } catch {
      return
    }
  } else {
    try {
      const { value } = await ElMessageBox.prompt(
        `即将批量驳回 ${selectedFaces.value.length} 名学生的人脸采集，请填写驳回说明（学生端可见）：`,
        '批量驳回人脸采集',
        {
          inputValue: '请本人在均匀明亮光线下、无面部遮挡重新采集特征',
          inputValidator: (v) => ((v || '').trim().length > 0 ? true : '驳回原因不能为空'),
          type: 'warning'
        }
      )
      rejectReason = value.trim()
    } catch {
      return
    }
  }
  batchFaceSaving.value = true
  let ok = 0
  let fail = 0
  for (const row of selectedFaces.value) {
    try {
      await api.post(`/api/v1/admin/students/${row.id}/face/review`, { approved, rejectReason })
      ok += 1
    } catch {
      fail += 1
    }
  }
  batchFaceSaving.value = false
  if (fail) ElMessage.warning(`处理完成：成功 ${ok} 人，失败 ${fail} 人`)
  else ElMessage.success(`已批量${approved ? '通过' : '驳回'} ${ok} 人`)
  await load()
  void refreshPending()
}

/* ---------------- 标签切换与路由参数联动 ---------------- */

function onTabChange(name: string | number) {
  if (name === 'requests') reqTabRef.value?.ensureLoaded()
}

function applyQueryParams() {
  if (route.query.tab === 'requests') {
    tab.value = 'requests'
    reqTabRef.value?.ensureLoaded()
  } else if (typeof route.query.faceStatus === 'string') {
    tab.value = 'students'
    query.faceStatus = route.query.faceStatus
  }
}

watch(
  () => [route.query.tab, route.query.faceStatus],
  () => {
    applyQueryParams()
    if (tab.value === 'students') void search()
  }
)

onAdminChange([ADMIN_EVENTS.STUDENT, ADMIN_EVENTS.FACE], load)
onAdminChange(ADMIN_EVENTS.CLASS, loadClasses)

onMounted(async () => {
  const fromQuery = Number(route.query.classId)
  if (Number.isFinite(fromQuery) && fromQuery > 0) query.classId = fromQuery
  applyQueryParams()
  await loadClasses()
  await load()
  await reqTabRef.value?.loadPendingCount()
})
</script>

<template>
  <div class="page">
    <div class="page-head">
      <h2>学生管理<span v-if="gradeLabel" class="head-sub">{{ gradeLabel }}</span></h2>
      <div>
        <el-button @click="importOpen = true">CSV 导入</el-button>
        <el-button type="primary" @click="openCreate">新建学生</el-button>
      </div>
    </div>

    <el-card shadow="never">
      <el-tabs v-model="tab" @tab-change="onTabChange">
        <el-tab-pane name="students" label="学生列表">
          <div class="filters">
            <el-select
              v-model="query.classId"
              clearable
              filterable
              placeholder="全部班级"
              style="width: 200px"
              @change="search"
            >
              <el-option v-for="c in classes" :key="c.id" :label="c.name" :value="c.id" />
            </el-select>
            <el-input
              v-model="query.keyword"
              placeholder="姓名 / 学号"
              clearable
              style="width: 175px"
              @keyup.enter="search"
            />
            <el-select v-model="query.faceStatus" clearable placeholder="人脸状态" style="width: 130px" @change="search">
              <el-option label="待审核" value="PENDING_REVIEW" />
              <el-option label="已通过" value="ACTIVE" />
              <el-option label="已驳回" value="REJECTED" />
              <el-option label="未采集" value="NONE" />
            </el-select>
            <el-select v-model="query.activated" clearable placeholder="账号激活" style="width: 125px" @change="search">
              <el-option label="已激活" value="true" />
              <el-option label="未激活" value="false" />
            </el-select>
            <el-select v-model="query.status" clearable placeholder="学籍状态" style="width: 120px" @change="search">
              <el-option label="在读" value="ACTIVE" />
              <el-option label="已转出" value="TRANSFERRED" />
              <el-option label="已归档" value="ARCHIVED" />
            </el-select>
            <el-button type="primary" @click="search">查询</el-button>
            <template v-if="selectedFaces.length">
              <el-button size="small" type="success" :loading="batchFaceSaving" @click="batchReviewFace(true)">
                批量通过人脸 ({{ selectedFaces.length }})
              </el-button>
              <el-button size="small" type="danger" plain :loading="batchFaceSaving" @click="batchReviewFace(false)">
                批量驳回 ({{ selectedFaces.length }})
              </el-button>
            </template>
          </div>

          <el-table
            :data="rows"
            v-loading="loading"
            :row-class-name="rowClass"
            @selection-change="(v: StudentRow[]) => (selectedFaces = v)"
          >
            <el-table-column
              type="selection"
              width="44"
              :selectable="(r: StudentRow) => r.faceStatus === 'PENDING_REVIEW'"
            />
            <el-table-column prop="studentNo" label="学号" width="140" />
            <el-table-column prop="name" label="姓名" width="110" />
            <el-table-column prop="className" label="班级" min-width="160" />
            <el-table-column label="账号" width="100">
              <template #default="{ row }">
                <el-tag size="small" :type="row.activated ? 'success' : 'info'">
                  {{ row.activated ? '已激活' : '未激活' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="人脸" width="110">
              <template #default="{ row }">
                <el-tag size="small" :type="faceTag[row.faceStatus] || 'info'">
                  {{ faceLabel[row.faceStatus] || row.faceStatus }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="学籍" width="100">
              <template #default="{ row }">
                <el-tag size="small" :type="row.status === 'ACTIVE' ? 'success' : 'info'">
                  {{ row.status === 'ACTIVE' ? '在读' : row.status === 'TRANSFERRED' ? '已转出' : '已归档' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="230" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
                <el-button link type="primary" @click="openFace(row)">
                  {{ row.faceStatus === 'PENDING_REVIEW' ? '审核人脸' : '人脸' }}
                </el-button>
                <el-button link type="danger" @click="remove(row)">删除</el-button>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="没有符合条件的学生记录，可新建或用 CSV 批量导入">
                <el-button @click="importOpen = true">CSV 导入</el-button>
              </el-empty>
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
        </el-tab-pane>

        <el-tab-pane name="requests">
          <template #label>
            <span>密码申请</span>
            <el-badge
              v-if="pendingCount"
              :value="pendingCount"
              :max="99"
              type="danger"
              style="margin-left: 6px; vertical-align: 1px"
            />
          </template>
          <StudentPasswordRequestTab ref="reqTabRef" @pending-change="pendingCount = $event" />
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <StudentFormDialog
      v-model:open="formDlg.open"
      :editing="formDlg.editing"
      :default-class-id="query.classId"
      :classes="classes"
      @saved="onSaved"
    />

    <StudentImportDialog
      v-model:open="importOpen"
      :default-class-code="defaultImportCode"
      :classes="classes"
      @imported="load"
    />

    <FaceReviewDialog v-model:open="faceDlg.open" :row="faceDlg.row" @reviewed="load" />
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
.head-sub {
  margin-left: 10px;
  font-size: 13px;
  font-weight: 400;
  color: #909399;
}
:deep(.el-table .hl) {
  --el-table-tr-bg-color: #f0f9eb;
}
</style>
