<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, messageOf } from '@/shared/api/client'
import FieldDiff from '@/shared/components/FieldDiff.vue'
import { refreshPending } from '@/shared/store/pending'
import type { StudentProfileRequestRow } from '@/shared/api/types'

const emit = defineEmits<{
  (e: 'pending-change', count: number): void
}>()

const reqPage = ref(1)
const reqSize = ref(10)
const reqTotal = ref(0)
const reqLoading = ref(false)
const requests = ref<StudentProfileRequestRow[]>([])
const selected = ref<StudentProfileRequestRow[]>([])
const batchSaving = ref(false)
const reqQuery = reactive({ status: 'PENDING', keyword: '' })

type TagType = 'success' | 'warning' | 'danger' | 'info' | 'primary'
const pwStatusLabel: Record<string, string> = {
  PENDING: '待审核',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  WITHDRAWN: '已撤回'
}
const pwStatusType: Record<string, TagType> = {
  PENDING: 'warning',
  APPROVED: 'success',
  REJECTED: 'danger',
  WITHDRAWN: 'info'
}

const pwDiffLines = [{ label: '登录密码', from: '••••••', to: '（申请重置）' }]

async function loadRequests() {
  reqLoading.value = true
  try {
    const data = await api.get<{ items: StudentProfileRequestRow[]; total: number }>(
      '/api/v1/admin/student-profile-requests',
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
    ElMessage.error(messageOf(err))
  } finally {
    reqLoading.value = false
  }
}

async function loadPendingCount() {
  try {
    const data = await api.get<{ total: number }>('/api/v1/admin/student-profile-requests', {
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
  row: null as StudentProfileRequestRow | null,
  approved: true,
  note: '',
  saving: false
})

function openHandle(row: StudentProfileRequestRow) {
  handleDlg.row = row
  handleDlg.approved = true
  handleDlg.note = ''
  handleDlg.open = true
}

async function submitHandle() {
  if (!handleDlg.row) return
  if (!handleDlg.approved && !handleDlg.note.trim()) {
    ElMessage.warning('驳回时要写清理由，学生端会看到这段话')
    return
  }
  handleDlg.saving = true
  try {
    await api.post(`/api/v1/admin/student-profile-requests/${handleDlg.row.id}/handle`, {
      approved: handleDlg.approved,
      note: handleDlg.note.trim() || null
    })
    handleDlg.open = false
    ElMessage.success(handleDlg.approved ? '已通过，学生旧密码与旧会话已失效' : '已驳回')
    await Promise.all([loadRequests(), loadPendingCount()])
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
        `确认批量通过已选的 ${selected.value.length} 条密码重置申请吗？通过后对应学生的旧密码与旧会话将立即失效。`,
        '批量通过密码申请',
        { type: 'warning', confirmButtonText: '确认批量通过' }
      )
    } catch {
      return
    }
  } else {
    try {
      const { value } = await ElMessageBox.prompt(
        `即将批量驳回 ${selected.value.length} 条密码申请，请填写驳回原因（学生端可见）：`,
        '批量驳回密码申请',
        {
          inputValidator: (v) => ((v || '').trim().length > 0 ? true : '驳回原因不能为空'),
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
      await api.post(`/api/v1/admin/student-profile-requests/${row.id}/handle`, { approved, note })
      ok += 1
    } catch {
      fail += 1
    }
  }
  batchSaving.value = false
  if (fail) ElMessage.warning(`处理完成：成功 ${ok} 条，失败 ${fail} 条`)
  else ElMessage.success(`已批量${approved ? '通过' : '驳回'} ${ok} 条申请`)
  await Promise.all([loadRequests(), loadPendingCount()])
  void refreshPending()
}

function shortTime(value?: string): string {
  return (value || '').replace('T', ' ').slice(0, 16)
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
        placeholder="学生姓名 / 学号"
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
      <span class="hint">学生忘记密码时在这里自助申请；通过审核才生效，旧会话立即失效。</span>
    </div>

    <el-table
      :data="requests"
      v-loading="reqLoading"
      @selection-change="(v: StudentProfileRequestRow[]) => (selected = v)"
    >
      <el-table-column type="selection" width="44" :selectable="(r: StudentProfileRequestRow) => r.status === 'PENDING'" />
      <el-table-column label="学生" width="160">
        <template #default="{ row }">
          <div>{{ row.studentName || '—' }}</div>
          <div class="sub">{{ row.studentNo || '' }}</div>
        </template>
      </el-table-column>
      <el-table-column prop="className" label="班级" min-width="140">
        <template #default="{ row }">{{ row.className || '—' }}</template>
      </el-table-column>
      <el-table-column label="申请变更" min-width="180">
        <template #default>
          <FieldDiff :lines="pwDiffLines" />
        </template>
      </el-table-column>
      <el-table-column prop="reason" label="申请说明" min-width="160">
        <template #default="{ row }">{{ row.reason || '—' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="pwStatusType[row.status]">
            {{ pwStatusLabel[row.status] || row.status }}
          </el-tag>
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
        <el-empty description="没有待处理的密码修改申请" />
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

    <el-dialog v-model="handleDlg.open" title="审核密码修改申请" width="480px">
      <el-descriptions :column="1" border size="small">
        <el-descriptions-item label="学生">
          {{ handleDlg.row?.studentName }}（{{ handleDlg.row?.studentNo }}）
        </el-descriptions-item>
        <el-descriptions-item label="班级">{{ handleDlg.row?.className || '—' }}</el-descriptions-item>
        <el-descriptions-item label="申请内容">重置登录密码</el-descriptions-item>
        <el-descriptions-item label="申请说明">{{ handleDlg.row?.reason || '—' }}</el-descriptions-item>
      </el-descriptions>
      <el-form label-width="80px" style="margin-top: 14px">
        <el-form-item label="审核结果">
          <el-radio-group v-model="handleDlg.approved">
            <el-radio :value="true">通过</el-radio>
            <el-radio :value="false">驳回</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="!handleDlg.approved" label="驳回理由">
          <el-input
            v-model="handleDlg.note"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
            placeholder="驳回必填，学生会看到这段话"
          />
        </el-form-item>
        <el-form-item v-else label="备注">
          <el-input
            v-model="handleDlg.note"
            type="textarea"
            :rows="2"
            maxlength="500"
            show-word-limit
            placeholder="选填，已核实本人等"
          />
        </el-form-item>
      </el-form>
      <p class="tip">通过后学生的新密码立即生效，旧密码与已登录会话全部失效；学生需要用新密码重新登录。</p>
      <template #footer>
        <el-button @click="handleDlg.open = false">取消</el-button>
        <el-button :type="handleDlg.approved ? 'primary' : 'danger'" :loading="handleDlg.saving" @click="submitHandle">
          {{ handleDlg.approved ? '确认通过' : '确认驳回' }}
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
.sub,
.tip {
  font-size: 12px;
  color: #909399;
}
</style>
