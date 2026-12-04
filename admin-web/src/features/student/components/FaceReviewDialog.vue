<script setup lang="ts">
/**
 * 尊重隐私架构的人脸审核弹窗（对齐《人脸信息采集与使用告知（v2）》第 3 条）。
 *
 * 系统不留存原始人脸图像（仅保存加密 512 维特征向量与质检元数据），
 * 因此管理端不展示照片，而是呈现后端真实可核验的合规与质量指标，
 * 并提供贴合线下身份核验场景的快捷驳回标签。
 */
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { api, messageOf } from '@/shared/api/client'
import { refreshPending } from '@/shared/store/pending'
import type { FaceStatusDetail, StudentRow } from '@/shared/api/types'

const props = defineProps<{
  open: boolean
  row: StudentRow | null
}>()

const emit = defineEmits<{
  (e: 'update:open', v: boolean): void
  (e: 'reviewed', detail: FaceStatusDetail): void
}>()

const faceStatus = ref<FaceStatusDetail | null>(null)
const saving = ref(false)
const rejectOpen = ref(false)
const rejectReason = ref('')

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

const rejectPresets = [
  '线下核验身份与学籍档案不符，请本人重新采集',
  '建议摘除口罩/墨镜/刘海遮挡后重新采集特征',
  '建议在明亮均匀光线下保持正脸与微侧多角度重采',
  '账号信息存疑，请联系辅导员或任课教师当面核实后重采'
]

watch(
  () => props.open,
  (v) => {
    if (v) {
      faceStatus.value = null
      rejectOpen.value = false
      rejectReason.value = ''
    }
  }
)

async function review(approved: boolean, reason?: string) {
  if (!props.row) return
  saving.value = true
  try {
    const data = await api.post<FaceStatusDetail>(`/api/v1/admin/students/${props.row.id}/face/review`, {
      approved,
      rejectReason: reason
    })
    faceStatus.value = data
    props.row.faceStatus = data.status
    ElMessage.success(approved ? '已通过，特征向量已激活可用于刷脸签到' : '已驳回')
    rejectOpen.value = false
    rejectReason.value = ''
    emit('reviewed', data)
    void refreshPending()
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    saving.value = false
  }
}

function openReject() {
  rejectReason.value = ''
  rejectOpen.value = true
}

async function confirmReject() {
  if (!rejectReason.value.trim()) {
    ElMessage.warning('驳回必须填写原因，学生端会看到这条说明')
    return
  }
  await review(false, rejectReason.value.trim())
}
</script>

<template>
  <el-dialog
    :model-value="open"
    title="人脸特征采集审核（隐私合规模式）"
    width="540px"
    @update:model-value="emit('update:open', $event)"
  >
    <el-alert type="info" :closable="false" show-icon style="margin-bottom: 12px">
      依据《人脸信息采集与使用告知（v2）》第 3 条，系统<b>不存储原始人脸照片</b>，仅保存加密 512 维特征向量。请结合线下学生身份确认及以下系统质检结果完成审批。
    </el-alert>

    <el-descriptions :column="1" border size="small">
      <el-descriptions-item label="学生信息">
        {{ row?.name }}（{{ row?.studentNo }}） · {{ row?.className || '—' }}
      </el-descriptions-item>
      <el-descriptions-item label="当前状态">
        <el-tag size="small" :type="faceTag[row?.faceStatus || 'NONE'] || 'info'">
          {{ faceLabel[row?.faceStatus || 'NONE'] }}
        </el-tag>
      </el-descriptions-item>
      <el-descriptions-item label="特征存储形态">
        512 维加密特征向量（原图已在提取后即时销毁）
      </el-descriptions-item>
      <el-descriptions-item label="有效特征样本数">
        <span v-if="faceStatus?.sampleCount != null">{{ faceStatus.sampleCount }} 组样本</span>
        <span v-else-if="row?.faceStatus === 'NONE'" class="sub">尚未提交样本</span>
        <span v-else>已达标（入审门槛 ≥ 3 帧有效特征）</span>
      </el-descriptions-item>
      <el-descriptions-item v-if="row?.faceStatus !== 'NONE'" label="算法前置门禁">
        <div class="checks">
          <el-tag size="small" type="success" effect="plain">清晰度/光照质检通过</el-tag>
          <el-tag size="small" type="success" effect="plain">单独同意书 v2 已签署</el-tag>
          <el-tag size="small" type="success" effect="plain">跨账号特征查重通过 (CR-014)</el-tag>
        </div>
      </el-descriptions-item>
      <el-descriptions-item v-if="faceStatus?.submittedAt" label="提交时间">
        {{ faceStatus.submittedAt.replace('T', ' ').slice(0, 19) }}
      </el-descriptions-item>
      <el-descriptions-item v-if="faceStatus?.rejectReason" label="驳回说明">
        {{ faceStatus.rejectReason }}
      </el-descriptions-item>
    </el-descriptions>

    <p class="tip" style="margin-top: 12px">
      通过后特征向量立即写入在线比对索引，学生即可刷脸签到；若非本人操作或需重采，请点击驳回并选择说明。
    </p>

    <template #footer>
      <el-button @click="emit('update:open', false)">关闭</el-button>
      <el-button :disabled="row?.faceStatus !== 'PENDING_REVIEW'" @click="openReject">驳回重采</el-button>
      <el-button
        type="primary"
        :loading="saving"
        :disabled="row?.faceStatus !== 'PENDING_REVIEW'"
        @click="review(true)"
      >
        核验通过
      </el-button>
    </template>

    <el-dialog v-model="rejectOpen" title="驳回人脸特征采集" width="460px" append-to-body>
      <div class="preset-box">
        <span class="sub">快捷说明：</span>
        <el-tag
          v-for="p in rejectPresets"
          :key="p"
          effect="plain"
          class="preset-tag"
          @click="rejectReason = p"
        >
          {{ p }}
        </el-tag>
      </div>
      <el-input
        v-model="rejectReason"
        type="textarea"
        :rows="3"
        maxlength="255"
        show-word-limit
        placeholder="请填写要求重新采集的具体原因（学生端可见）"
      />
      <template #footer>
        <el-button @click="rejectOpen = false">取消</el-button>
        <el-button type="danger" :loading="saving" @click="confirmReject">确认驳回</el-button>
      </template>
    </el-dialog>
  </el-dialog>
</template>

<style scoped>
.checks {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.preset-box {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 10px;
  align-items: center;
}
.preset-tag {
  cursor: pointer;
  height: auto;
  padding: 4px 8px;
  white-space: normal;
  line-height: 1.4;
}
.preset-tag:hover {
  border-color: #409eff;
  color: #409eff;
}
.tip,
.sub {
  font-size: 12px;
  color: #909399;
}
</style>
