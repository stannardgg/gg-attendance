<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, ApiError, messageOf } from '@/shared/api/client'
import FieldDiff from '@/shared/components/FieldDiff.vue'
import { refreshPending } from '@/shared/store/pending'
import { diffOfProfileRequest } from '@/shared/utils/profileDiff'
import type { ProfileRequestRow } from '@/shared/api/types'

const emit = defineEmits<{
  (e: 'pending-change', count: number): void
  (e: 'changed'): void
  (e: 'denied'): void
}>()

const requests = ref<ProfileRequestRow[]>([])
const reqTotal = ref(0)
const reqPage = ref(1)
const reqSize = ref(10)
const reqLoading = ref(false)
const selected = ref<ProfileRequestRow[]>([])
const batchSaving = ref(false)
const reqQuery = reactive({ status: 'PENDING', keyword: '' })

type TagType = 'success' | 'warning' | 'danger' | 'info' | 'primary'
const statusLabel: Record<string, string> = {
  PENDING: '待审核',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  WITHDRAWN: '已撤回'
}
const statusType: Record<string, TagType> = {
  PENDING: 'warning',
  APPROVED: 'success',
  REJECTED: 'danger',
  WITHDRAWN: 'info'
}

function shortTime(value?: string): string {
  return (value || '').replace('T', ' ').slice(0, 16)
}

async function loadRequests() {
  reqLoading.value = true
  try {
    const data = await api.get<{ items: ProfileRequestRow[]; total: number }>(
      '/api/v1/admin/teacher-profile-requests',
      {
        page: reqPage.value,
        size: reqSize.value,
        status: reqQuery.status === 'ALL' ? '' : reqQuery.status,
        keyword: reqQuery.keyword
      }
    )
    requests.value = data.items ?? []
    reqTotal.value = data.total ?? 0
    selected.value = []
  } catch (err) {
    if (err instanceof ApiError && err.code === 'FA-1003') {
      emit('denied')
      return
    }
    ElMessage.error(messageOf(err))
  } finally {
    reqLoading.value = false
  }
}

async function loadPendingCount() {
  try {
    const data = await api.get<{ total: number }>('/api/v1/admin/teacher-profile-requests', {
      page: 1,
      size: 1,
      status: 'PENDING'
    })
    emit('pending-change', data.total ?? 0)
  } catch {
    /* 忽略红点异常 */
  }
}

function searchReq() {
  reqPage.value = 1
  return loadRequests()
}

const handleDlg = reactive({
  open: false,
  row: null as ProfileRequestRow | null,
  approved: true,
  note: '',
  saving: false
})

function openHandle(row: ProfileRequestRow) {
  handleDlg.row = row
  handleDlg.approved = true
  handleDlg.note = ''
  handleDlg.open = true
}

async function submitHandle() {
  if (!handleDlg.row) return
  if (!handleDlg.approved && !handleDlg.note.trim()) {
    ElMessage.warning('驳回时要写清理由，教师端会看到这段话')
    return
  }
  handleDlg.saving = true
  try {
    await api.post(`/api/v1/admin/teacher-profile-requests/${handleDlg.row.id}/handle`, {
      approved: handleDlg.approved,
      note: handleDlg.note.trim() || null
    })
    handleDlg.open = false
    ElMessage.success(handleDlg.approved ? '已通过，修改已生效' : '已驳回')
    await Promise.all([loadRequests(), loadPendingCount()])
    emit('changed')
    void refreshPending()
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    handleDlg.saving = false
  }
}

async function batchHandle(approved: boolean) {
  if (!selected.value.length) return
  let note: string | null = null
  if (approved) {
    try {
      await ElMessageBox.confirm(
        `确认批量通过已选的 ${selected.value.length} 条教师资料修改申请吗？涉及登录凭据的申请通过后会话将立即刷新。`,
        '批量通过资料申请',
        { type: 'warning', confirmButtonText: '确认批量通过' }
      )
    } catch {
      return
    }
  } else {
    try {
      const { value } = await ElMessageBox.prompt(
        `即将批量驳回 ${selected.value.length} 条修改申请，请填写驳回理由（教师端可见）：`,
        '批量驳回资料申请',
        {
          inputValidator: (v) => ((v || '').trim().length > 0 ? true : '驳回理由不能为空'),
          type: 'warning'
        }
      )
      note = value.trim()
    } catch {
      return
    }
  }
  batchSaving.value = true
  let ok = 0
  let fail = 0
  for (const row of selected.value) {
    try {
      await api.post(`/api/v1/admin/teacher-profile-requests/${row.id}/handle`, { approved, note })
      ok += 1
    } catch {
      fail += 1
    }
  }
  batchSaving.value = false
  if (fail) ElMessage.warning(`处理完成：成功 ${ok} 条，失败 ${fail} 条`)
  else ElMessage.success(`已批量${approved ? '通过' : '驳回'} ${ok} 条申请`)
  await Promise.all([loadRequests(), loadPendingCount()])
  emit('changed')
  void refreshPending()
}

defineExpose({
  ensureLoaded() {
    if (!requests.value.length) void loadRequests()
  },
  loadPendingCount
})
</script>

<template>
  <div>
    <div class="filters">
      <el-select v-model="reqQuery.status" style="width: 140px" @change="searchReq">
        <el-option label="待审核" value="PENDING" />
        <el-option label="已通过" value="APPROVED" />
        <el-option label="已驳回" value="REJECTED" />
        <el-option label="已撤回" value="WITHDRAWN" />
        <el-option label="全部" value="ALL" />
      </el-select>
      <el-input
        v-model="reqQuery.keyword"
        placeholder="教师姓名 / 工号"
        clearable
        style="width: 200px"
        @keyup.enter="searchReq"
      />
      <el-button @click="searchReq">查询</el-button>
      <template v-if="selected.length">
        <el-button size="small" type="success" :loading="batchSaving" @click="batchHandle(true)">
          批量通过 ({{ selected.length }})
        </el-button>
        <el-button size="small" type="danger" plain :loading="batchSaving" @click="batchHandle(false)">
          批量驳回 ({{ selected.length }})
        </el-button>
      </template>
      <span class="hint">教师可申请改姓名 / 院系 / 职称 / 登录用户名 / 密码；通过审核才生效。</span>
    </div>

    <el-table
      :data="requests"
      v-loading="reqLoading"
      @selection-change="(v: ProfileRequestRow[]) => (selected = v)"
    >
      <el-table-column type="selection" width="44" :selectable="(r: ProfileRequestRow) => r.status === 'PENDING'" />
      <el-table-column label="教师" width="150">
        <template #default="{ row }">
          <div>{{ row.teacherName || '—' }}</div>
          <div class="sub">{{ row.teacherNo || '' }}</div>
        </template>
      </el-table-column>
      <el-table-column label="申请变更" min-width="260">
        <template #default="{ row }">
          <FieldDiff :lines="diffOfProfileRequest(row)" />
        </template>
      </el-table-column>
      <el-table-column prop="reason" label="申请说明" min-width="160">
        <template #default="{ row }">{{ row.reason || '—' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="statusType[row.status]">{{ statusLabel[row.status] || row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="提交时间" width="150">
        <template #default="{ row }">{{ shortTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="审核意见" min-width="160">
        <template #default="{ row }">
          <div>{{ row.reviewNote || '—' }}</div>
          <div v-if="row.reviewerUsername" class="sub">{{ row.reviewerUsername }} · {{ shortTime(row.reviewedAt) }}</div>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="90" fixed="right">
        <template #default="{ row }">
          <el-button v-if="row.status === 'PENDING'" link type="primary" @click="openHandle(row)">审核</el-button>
          <span v-else class="sub">—</span>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty description="没有待处理的修改申请" />
      </template>
    </el-table>

    <el-pagination
      v-model:current-page="reqPage"
      v-model:page-size="reqSize"
      :page-sizes="[10, 20, 50]"
      :total="reqTotal"
      layout="total, sizes, prev, pager, next"
      style="margin-top: 12px; justify-content: flex-end"
      @current-change="loadRequests"
      @size-change="searchReq"
    />

    <el-dialog v-model="handleDlg.open" title="审核修改申请" width="520px">
      <div class="review-head">
        <strong>{{ handleDlg.row?.teacherName }}</strong>
        <span class="sub">（{{ handleDlg.row?.teacherNo }}）</span>
      </div>
      <div class="review-diff">
        <FieldDiff v-if="handleDlg.row" :lines="diffOfProfileRequest(handleDlg.row)" />
        <div v-if="handleDlg.row?.reason" class="review-reason">申请说明：{{ handleDlg.row.reason }}</div>
      </div>
      <el-alert
        v-if="handleDlg.row?.passwordChange || handleDlg.row?.newUsername"
        type="warning"
        :closable="false"
        show-icon
        style="margin-top: 10px"
        title="通过后该教师的登录凭据立即变更，已登录的会话会失效，需要用新凭据重新登录。"
      />
      <el-form label-width="80px" style="margin-top: 12px">
        <el-form-item label="结论">
          <el-radio-group v-model="handleDlg.approved">
            <el-radio :value="true">通过</el-radio>
            <el-radio :value="false">驳回</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item :label="handleDlg.approved ? '备注' : '理由'">
          <el-input
            v-model="handleDlg.note"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
            :placeholder="handleDlg.approved ? '可选，教师端可见' : '必填，教师端会看到这段话'"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="handleDlg.open = false">取消</el-button>
        <el-button type="primary" :loading="handleDlg.saving" @click="submitHandle">
          {{ handleDlg.approved ? '通过并生效' : '驳回' }}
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
.hint,
.sub {
  font-size: 12px;
  color: #909399;
}
.review-head {
  margin-bottom: 8px;
}
.review-diff {
  background: #f7f8fa;
  border-radius: 6px;
  padding: 10px 12px;
}
.review-reason {
  margin-top: 8px;
  font-size: 13px;
  color: #606266;
}
</style>
