<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { api, messageOf } from '@/shared/api/client'
import type { TeacherRow } from '@/shared/api/types'

const props = defineProps<{
  open: boolean
  editing: TeacherRow | null
}>()

const emit = defineEmits<{
  (e: 'update:open', v: boolean): void
  (e: 'saved'): void
}>()

const form = reactive({
  teacherNo: '',
  name: '',
  password: '',
  department: '',
  title: '',
  status: 'ACTIVE' as 'ACTIVE' | 'DISABLED'
})
const saving = ref(false)
const dialogTitle = computed(() => (props.editing ? '编辑教师' : '新建教师'))

watch(
  () => props.open,
  (v) => {
    if (!v) return
    if (props.editing) {
      Object.assign(form, {
        teacherNo: props.editing.teacherNo,
        name: props.editing.name,
        password: '',
        department: props.editing.department ?? '',
        title: props.editing.title ?? '',
        status: (props.editing.status === 'DISABLED' ? 'DISABLED' : 'ACTIVE') as 'ACTIVE' | 'DISABLED'
      })
    } else {
      Object.assign(form, {
        teacherNo: '',
        name: '',
        password: '',
        department: '',
        title: '',
        status: 'ACTIVE'
      })
    }
  }
)

async function save() {
  if (!form.name.trim()) {
    ElMessage.warning('请填写姓名')
    return
  }
  if (props.editing && form.password) {
    if (form.password.length < 8 || !/[A-Za-z]/.test(form.password) || !/\d/.test(form.password)) {
      ElMessage.warning('重置密码需至少 8 位，且同时包含字母与数字')
      return
    }
  }
  saving.value = true
  try {
    if (props.editing) {
      const patch: Record<string, unknown> = { name: form.name.trim() }
      if ((form.department || '') !== (props.editing.department ?? '')) patch.department = form.department || ''
      if ((form.title || '') !== (props.editing.title ?? '')) patch.title = form.title || ''
      if (form.status !== props.editing.status) patch.status = form.status
      if (form.password) patch.password = form.password
      await api.put(`/api/v1/admin/teachers/${props.editing.id}`, patch)
    } else {
      if (!form.teacherNo.trim()) {
        ElMessage.warning('请填写工号')
        saving.value = false
        return
      }
      if (form.password.length < 8) {
        ElMessage.warning('初始密码至少 8 位')
        saving.value = false
        return
      }
      await api.post('/api/v1/admin/teachers', {
        teacherNo: form.teacherNo.trim(),
        name: form.name.trim(),
        password: form.password,
        department: form.department || null,
        title: form.title || null
      })
    }
    emit('update:open', false)
    emit('saved')
    ElMessage.success('已保存')
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="open"
    :title="dialogTitle"
    width="460px"
    @update:model-value="emit('update:open', $event)"
  >
    <el-form label-width="90px">
      <el-form-item label="工号">
        <el-input v-model="form.teacherNo" :disabled="!!editing" maxlength="32" />
        <div v-if="editing" class="sub">
          工号即登录用户名，如需变更请让教师在「我的资料」提交申请，审核后生效。
        </div>
      </el-form-item>
      <el-form-item label="姓名">
        <el-input v-model="form.name" maxlength="64" />
      </el-form-item>
      <el-form-item v-if="!editing" label="初始密码">
        <el-input
          v-model="form.password"
          type="password"
          show-password
          maxlength="64"
          placeholder="至少 8 位，由教师首次登录后自行修改"
        />
      </el-form-item>
      <el-form-item label="院系">
        <el-input v-model="form.department" maxlength="120" />
      </el-form-item>
      <el-form-item label="职称">
        <el-input v-model="form.title" maxlength="64" />
      </el-form-item>
      <el-form-item v-if="editing" label="状态">
        <el-radio-group v-model="form.status">
          <el-radio value="ACTIVE">正常</el-radio>
          <el-radio value="DISABLED">停用</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="editing" label="重置密码">
        <el-input
          v-model="form.password"
          type="password"
          show-password
          maxlength="64"
          placeholder="留空表示不改；教师忘记密码时用这里重置"
        />
        <div class="sub">填写后该教师所有已登录会话立即失效，需用新密码重新登录。</div>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="emit('update:open', false)">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.sub {
  font-size: 12px;
  color: #909399;
}
</style>
