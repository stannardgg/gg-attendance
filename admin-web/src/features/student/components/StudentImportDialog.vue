<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { UploadFilled } from '@element-plus/icons-vue'
import { ElMessage, type UploadFile } from 'element-plus'
import { messageOf, request } from '@/shared/api/client'
import type { ClassRow, ImportResult } from '@/shared/api/types'

const props = defineProps<{
  open: boolean
  defaultClassCode?: string
  classes: ClassRow[]
}>()

const emit = defineEmits<{
  (e: 'update:open', v: boolean): void
  (e: 'imported'): void
}>()

const state = reactive({
  classCode: '',
  fileName: '',
  uploading: false
})
const importResult = ref<ImportResult | null>(null)
const previewRows = ref<{ line: number; studentNo: string; name: string }[]>([])
const totalDataLines = ref(0)
let pickedFile: File | null = null

watch(
  () => props.open,
  (v) => {
    if (!v) return
    state.classCode = props.defaultClassCode ?? ''
    state.fileName = ''
    importResult.value = null
    previewRows.value = []
    totalDataLines.value = 0
    pickedFile = null
  }
)

async function handleFileChange(uploadFile: UploadFile) {
  const raw = uploadFile.raw ?? null
  pickedFile = raw
  state.fileName = raw?.name ?? ''
  importResult.value = null
  previewRows.value = []
  totalDataLines.value = 0
  if (!raw) return
  try {
    const text = await raw.text()
    const lines = text
      .replace(/^\uFEFF/, '')
      .split(/\r?\n/)
      .map((l) => l.trim())
      .filter(Boolean)
    if (lines.length <= 1) return
    totalDataLines.value = lines.length - 1
    previewRows.value = lines.slice(1, 6).map((line, idx) => {
      const [studentNo = '', name = ''] = line.split(',').map((s) => s.trim())
      return { line: idx + 2, studentNo, name }
    })
  } catch {
    previewRows.value = []
  }
}

function downloadTemplate() {
  const bom = '\uFEFF'
  const csv = `${bom}studentNo,name\n2024010101,张三\n2024010102,李四\n`
  const url = URL.createObjectURL(new Blob([csv], { type: 'text/csv;charset=utf-8' }))
  const a = document.createElement('a')
  a.href = url
  a.download = 'students-template.csv'
  a.click()
  URL.revokeObjectURL(url)
}

async function doImport() {
  if (!state.classCode.trim()) {
    ElMessage.warning('请选择目标班级或填写班级邀请码')
    return
  }
  if (!pickedFile) {
    ElMessage.warning('请拖入或选择 CSV 文件')
    return
  }
  state.uploading = true
  try {
    const body = new FormData()
    body.append('file', pickedFile)
    body.append('classCode', state.classCode.trim().toUpperCase())
    const data = await request<ImportResult>('/api/v1/admin/students/import', {
      method: 'POST',
      body
    })
    importResult.value = data
    emit('imported')
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    state.uploading = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="open"
    title="CSV 批量导入学生"
    width="620px"
    @update:model-value="emit('update:open', $event)"
  >
    <el-alert type="info" :closable="false" show-icon style="margin-bottom: 14px">
      表头固定 <code>studentNo,name</code>；逐行校验、已成功的行不回滚，失败行会带行号（从 1 起，含表头）返回原因。
    </el-alert>

    <el-form label-width="95px">
      <el-form-item label="目标班级">
        <el-select
          v-model="state.classCode"
          filterable
          allow-create
          default-first-option
          placeholder="选择班级，或直接输入班级码（如 CS2401）"
          style="width: 320px"
        >
          <el-option v-for="c in classes" :key="c.id" :label="`${c.name}（${c.code}）`" :value="c.code" />
        </el-select>
        <el-button link type="primary" style="margin-left: 12px" @click="downloadTemplate">下载 CSV 模板</el-button>
      </el-form-item>

      <el-form-item label="上传文件">
        <el-upload
          drag
          action="#"
          :auto-upload="false"
          :show-file-list="false"
          accept=".csv,text/csv"
          class="drag-box"
          @change="handleFileChange"
        >
          <el-icon class="el-icon--upload"><UploadFilled /></el-icon>
          <div class="el-upload__text">
            <template v-if="state.fileName">
              已选文件：<b>{{ state.fileName }}</b>（共 {{ totalDataLines }} 条记录，点击或拖拽可替换）
            </template>
            <template v-else>将 CSV 文件拖到此处，或 <em>点击选择</em></template>
          </div>
        </el-upload>
      </el-form-item>
    </el-form>

    <div v-if="previewRows.length && !importResult" class="preview">
      <div class="preview-title">导入前预览（前 {{ previewRows.length }} 行 / 共 {{ totalDataLines }} 行）</div>
      <el-table :data="previewRows" size="small" border>
        <el-table-column prop="line" label="行号" width="70" />
        <el-table-column prop="studentNo" label="学号 (studentNo)" width="180" />
        <el-table-column prop="name" label="姓名 (name)" />
      </el-table>
    </div>

    <div v-if="importResult" class="result">
      <div class="result-head">
        <el-tag type="success">成功 {{ importResult.created + importResult.updated }}</el-tag>
        <el-tag v-if="importResult.failed" type="danger">失败 {{ importResult.failed }}</el-tag>
        <span class="tip">共 {{ importResult.total }} 行</span>
      </div>
      <el-table v-if="importResult.errors?.length" :data="importResult.errors" size="small" max-height="220">
        <el-table-column prop="line" label="行号" width="70" />
        <el-table-column prop="studentNo" label="学号" width="130">
          <template #default="{ row }">{{ row.studentNo || '—' }}</template>
        </el-table-column>
        <el-table-column prop="reason" label="原因" />
      </el-table>
    </div>

    <template #footer>
      <el-button @click="emit('update:open', false)">关闭</el-button>
      <el-button type="primary" :loading="state.uploading" @click="doImport">开始导入</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.drag-box {
  width: 100%;
}
.drag-box :deep(.el-upload) {
  width: 100%;
}
.drag-box :deep(.el-upload-dragger) {
  width: 100%;
  padding: 18px 12px;
}
.preview {
  margin-top: 6px;
}
.preview-title {
  font-size: 12px;
  font-weight: 600;
  color: #606266;
  margin-bottom: 6px;
}
.result {
  margin-top: 10px;
}
.result-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
}
.tip {
  font-size: 12px;
  color: #909399;
}
</style>
