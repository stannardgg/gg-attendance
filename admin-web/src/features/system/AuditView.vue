<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { CopyDocument } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { api, messageOf } from '@/shared/api/client'
import type { AuditRow } from '@/shared/api/types'

const loading = ref(false)
const rows = ref<AuditRow[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const query = reactive({ action: '', targetType: '', range: [] as string[] })

const actionHints: Record<string, string> = {
  CLASS_CREATE: '新建班级',
  CLASS_UPDATE: '编辑班级',
  CLASS_DELETE: '删除班级',
  CLASS_ARCHIVE: '归档班级',
  COURSE_CREATE: '新建课程',
  COURSE_UPDATE: '编辑课程',
  COURSE_DELETE: '删除课程',
  COURSE_ARCHIVE: '归档课程',
  STUDENT_CREATE: '新建学生',
  STUDENT_UPDATE: '编辑学生',
  STUDENT_TRANSFER: '学生转班',
  STUDENT_DELETE: '删除学生',
  STUDENT_IMPORT: 'CSV 导入',
  FACE_REVIEW: '人脸审核',
  SESSION_CREATE: '发起签到',
  SESSION_CLOSE: '结束签到',
  SESSION_ROTATE_QR: '强制换码',
  ATTENDANCE_ADJUST: '手动改考勤',
  CHECKIN_COMMIT: '学生签到',
  APPEAL_HANDLE: '处理申诉',
  TEACHER_CREATE: '新建教师',
  TEACHER_UPDATE: '编辑教师',
  TEACHER_DELETE: '删除教师',
  SCOPE_GRANT: '授权范围',
  SCOPE_REVOKE: '撤销授权',
  CONFIG_UPDATE: '修改配置',
  AGENT_WRITE: 'Agent 写操作',
  AGENT_UNDO: 'Agent 撤销'
}

const actionOptions = Object.entries(actionHints).map(([code, label]) => ({
  value: code,
  label: `${label}（${code}）`
}))

const targetTypeOptions = [
  { value: 'class', label: '班级 (class)' },
  { value: 'course', label: '课程 (course)' },
  { value: 'student', label: '学生 (student)' },
  { value: 'teacher', label: '教师 (teacher)' },
  { value: 'session', label: '签到场次 (session)' },
  { value: 'attendance', label: '考勤记录 (attendance)' },
  { value: 'appeal', label: '申诉 (appeal)' },
  { value: 'config', label: '系统配置 (config)' }
]

/** 兼容历史小写点号格式（class.create）；查不到就原样返回，不吞掉信息。 */
function actionLabel(action?: string): string {
  if (!action) return '—'
  return actionHints[action] || actionHints[action.toUpperCase().replace(/\./g, '_')] || action
}

async function load() {
  loading.value = true
  try {
    const data = await api.get<{ items: AuditRow[]; total: number }>('/api/v1/admin/audit-logs', {
      page: page.value,
      size: size.value,
      action: query.action,
      targetType: query.targetType,
      dateFrom: query.range?.[0],
      dateTo: query.range?.[1]
    })
    rows.value = data.items ?? []
    total.value = data.total ?? 0
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    loading.value = false
  }
}

/* ---------------- 详情抽屉 & 字段级 JSON Diff ---------------- */

const detail = reactive({ open: false, row: null as AuditRow | null, showRaw: false })

function openDetail(row: AuditRow) {
  detail.row = row
  detail.showRaw = false
  detail.open = true
}

function parseJsonLike(v: unknown): Record<string, unknown> | null {
  if (v === null || v === undefined) return null
  if (typeof v === 'string') {
    try {
      const parsed = JSON.parse(v)
      return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : null
    } catch {
      return null
    }
  }
  if (typeof v === 'object' && !Array.isArray(v)) return v as Record<string, unknown>
  return null
}

function formatScalar(v: unknown): string {
  if (v === undefined) return '（未设置）'
  if (v === null) return 'null'
  if (v === '') return '（空字符串）'
  if (typeof v === 'object') {
    try {
      return JSON.stringify(v)
    } catch {
      return String(v)
    }
  }
  return String(v)
}

interface JsonDiffEntry {
  key: string
  kind: 'added' | 'removed' | 'changed' | 'same'
  beforeText: string
  afterText: string
}

const diffEntries = computed<JsonDiffEntry[]>(() => {
  const row = detail.row
  if (!row) return []
  const b = parseJsonLike(row.before)
  const a = parseJsonLike(row.after)
  if (!b && !a) return []
  const keys = [...new Set([...Object.keys(b ?? {}), ...Object.keys(a ?? {})])]
  return keys
    .map((key): JsonDiffEntry => {
      const hasB = b != null && Object.prototype.hasOwnProperty.call(b, key)
      const hasA = a != null && Object.prototype.hasOwnProperty.call(a, key)
      const vb = hasB ? b![key] : undefined
      const va = hasA ? a![key] : undefined
      const sb = formatScalar(vb)
      const sa = formatScalar(va)
      let kind: JsonDiffEntry['kind'] = 'same'
      if (!hasB && hasA) kind = 'added'
      else if (hasB && !hasA) kind = 'removed'
      else if (sb !== sa) kind = 'changed'
      return { key, kind, beforeText: sb, afterText: sa }
    })
    .sort((x, y) => {
      const rank = { changed: 0, added: 1, removed: 2, same: 3 }
      return rank[x.kind] - rank[y.kind]
    })
})

function pretty(v: unknown) {
  if (v === null || v === undefined) return '—'
  try {
    return typeof v === 'string' ? JSON.stringify(JSON.parse(v), null, 2) : JSON.stringify(v, null, 2)
  } catch {
    return String(v)
  }
}

async function copyTraceId(traceId?: string) {
  if (!traceId) return
  try {
    await navigator.clipboard.writeText(traceId)
    ElMessage.success('已复制 traceId')
  } catch {
    ElMessage.warning('当前浏览器环境不支持剪贴板写入，请手动选中复制')
  }
}

function fmt(t?: string) {
  return (t || '').replace('T', ' ').slice(0, 19) || '—'
}

function search() {
  page.value = 1
  return load()
}

function reset() {
  query.action = ''
  query.targetType = ''
  query.range = []
  search()
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-head">
      <h2>审计日志</h2>
    </div>

    <el-card shadow="never">
      <div class="filters">
        <el-select
          v-model="query.action"
          filterable
          allow-create
          default-first-option
          clearable
          placeholder="选择或输入动作（如 编辑班级）"
          style="width: 250px"
          @change="search"
        >
          <el-option v-for="o in actionOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>

        <el-select
          v-model="query.targetType"
          filterable
          allow-create
          default-first-option
          clearable
          placeholder="对象类型（如 class）"
          style="width: 185px"
          @change="search"
        >
          <el-option v-for="o in targetTypeOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>

        <el-date-picker
          v-model="query.range"
          type="datetimerange"
          value-format="YYYY-MM-DDTHH:mm:ss"
          start-placeholder="开始时间"
          end-placeholder="结束时间"
          style="width: 340px"
          @change="search"
        />
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </div>

      <el-table :data="rows" v-loading="loading">
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作人" width="150">
          <template #default="{ row }">
            <div>{{ row.actorName || '系统' }}</div>
            <div class="sub">{{ row.actorRole || '' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="动作" min-width="180">
          <template #default="{ row }">
            <div>{{ actionLabel(row.action) }}</div>
            <div class="sub">{{ row.action }}</div>
          </template>
        </el-table-column>
        <el-table-column label="对象" width="170">
          <template #default="{ row }">
            <span v-if="row.targetType">{{ row.targetType }}#{{ row.targetId ?? '—' }}</span>
            <span v-else class="sub">—</span>
          </template>
        </el-table-column>
        <el-table-column prop="clientIp" label="来源 IP" width="140">
          <template #default="{ row }">{{ row.clientIp || '—' }}</template>
        </el-table-column>
        <el-table-column prop="traceId" label="traceId" width="190">
          <template #default="{ row }">
            <div v-if="row.traceId" class="trace-cell">
              <span class="mono trace-txt" :title="row.traceId">{{ row.traceId }}</span>
              <el-button link type="primary" :icon="CopyDocument" @click="copyTraceId(row.traceId)" />
            </div>
            <span v-else class="sub">—</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="没有符合条件的审计记录" />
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

    <el-drawer v-model="detail.open" title="审计详情" size="620px">
      <el-descriptions :column="1" border size="small">
        <el-descriptions-item label="时间">{{ fmt(detail.row?.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="操作人">
          {{ detail.row?.actorName || '系统' }}（{{ detail.row?.actorRole || '—' }}）
        </el-descriptions-item>
        <el-descriptions-item label="动作">
          {{ actionLabel(detail.row?.action) }}
          <span class="sub" style="margin-left: 6px">{{ detail.row?.action }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="对象">
          {{ detail.row?.targetType || '—' }} #{{ detail.row?.targetId ?? '—' }}
        </el-descriptions-item>
        <el-descriptions-item label="来源 IP">{{ detail.row?.clientIp || '—' }}</el-descriptions-item>
        <el-descriptions-item label="traceId">
          <span class="mono">{{ detail.row?.traceId || '—' }}</span>
          <el-button
            v-if="detail.row?.traceId"
            link
            type="primary"
            size="small"
            :icon="CopyDocument"
            style="margin-left: 8px"
            @click="copyTraceId(detail.row?.traceId)"
          >
            复制
          </el-button>
        </el-descriptions-item>
      </el-descriptions>

      <div class="diff-head">
        <strong>字段级变更对比</strong>
        <el-switch v-model="detail.showRaw" active-text="查看原始 JSON" size="small" />
      </div>

      <template v-if="!detail.showRaw && diffEntries.length">
        <div class="diff-table">
          <div v-for="d in diffEntries" :key="d.key" class="diff-row" :class="`is-${d.kind}`">
            <div class="diff-key">
              <span class="mono">{{ d.key }}</span>
              <el-tag v-if="d.kind === 'added'" size="small" type="success">新增</el-tag>
              <el-tag v-else-if="d.kind === 'removed'" size="small" type="danger">移除</el-tag>
              <el-tag v-else-if="d.kind === 'changed'" size="small" type="warning">变更</el-tag>
            </div>
            <div class="diff-vals">
              <template v-if="d.kind === 'added'">
                <span class="val-after">{{ d.afterText }}</span>
              </template>
              <template v-else-if="d.kind === 'removed'">
                <span class="val-before">{{ d.beforeText }}</span>
              </template>
              <template v-else-if="d.kind === 'changed'">
                <span class="val-before">{{ d.beforeText }}</span>
                <span class="arrow">→</span>
                <span class="val-after">{{ d.afterText }}</span>
              </template>
              <template v-else>
                <span class="val-same">{{ d.afterText }}</span>
              </template>
            </div>
          </div>
        </div>
      </template>

      <template v-else>
        <div class="json-block">
          <div class="json-title">变更前</div>
          <pre>{{ pretty(detail.row?.before) }}</pre>
        </div>
        <div class="json-block">
          <div class="json-title">变更后</div>
          <pre>{{ pretty(detail.row?.after) }}</pre>
        </div>
      </template>
    </el-drawer>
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
.sub {
  font-size: 12px;
  color: #909399;
}
.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
}
.trace-cell {
  display: flex;
  align-items: center;
  gap: 4px;
}
.trace-txt {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 140px;
}
.diff-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 16px 0 8px;
  font-size: 13px;
}
.diff-table {
  border: 1px solid #ebeef5;
  border-radius: 6px;
  overflow: hidden;
}
.diff-row {
  display: grid;
  grid-template-columns: 170px 1fr;
  gap: 10px;
  padding: 8px 12px;
  border-bottom: 1px solid #f0f2f5;
  font-size: 12px;
  align-items: start;
}
.diff-row:last-child {
  border-bottom: none;
}
.diff-row.is-changed {
  background: #fffbeb;
}
.diff-row.is-added {
  background: #f0fdf4;
}
.diff-row.is-removed {
  background: #fef2f2;
}
.diff-key {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.diff-vals {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  word-break: break-all;
}
.val-before {
  color: #b91c1c;
  text-decoration: line-through;
  background: rgba(239, 68, 68, 0.08);
  padding: 1px 5px;
  border-radius: 3px;
}
.val-after {
  color: #15803d;
  font-weight: 600;
  background: rgba(34, 197, 94, 0.12);
  padding: 1px 5px;
  border-radius: 3px;
}
.val-same {
  color: #606266;
}
.arrow {
  color: #909399;
}
.json-block {
  margin-top: 12px;
}
.json-title {
  font-size: 13px;
  color: #606266;
  margin-bottom: 6px;
}
.json-block pre {
  margin: 0;
  background: #fafafa;
  border: 1px solid #f0f0f0;
  border-radius: 6px;
  padding: 10px;
  font-size: 12px;
  line-height: 1.6;
  max-height: 280px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-all;
}
</style>
