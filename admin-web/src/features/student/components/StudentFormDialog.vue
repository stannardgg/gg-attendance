<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { api, messageOf } from '@/shared/api/client'
import type { ClassRow, StudentRow } from '@/shared/api/types'

const props = defineProps<{
  open: boolean
  editing: StudentRow | null
  defaultClassId?: number
  classes: ClassRow[]
}>()

const emit = defineEmits<{
  (e: 'update:open', v: boolean): void
  (e: 'saved', id: number): void
}>()

const form = reactive({
  studentNo: '',
  name: '',
  classId: undefined as number | undefined
})
const saving = ref(false)
const title = computed(() => (props.editing ? '编辑学生' : '新建学生'))

watch(
  () => props.open,
  (v) => {
    if (!v) return
    if (props.editing) {
      Object.assign(form, {
        studentNo: props.editing.studentNo,
        name: props.editing.name,
        classId: props.editing.classId
      })
    } else {
      Object.assign(form, {
        studentNo: '',
        name: '',
        classId: props.defaultClassId
      })
    }
  }
)

async function save() {
  if (!form.studentNo.trim() || !form.name.trim() || !form.classId) {
    ElMessage.warning('学号、姓名、班级都要填')
    return
  }
  saving.value = true
  try {
    let savedId: number
    if (props.editing) {
      const patch: Record<string, unknown> = {}
      if (form.name.trim() !== props.editing.name) patch.name = form.name.trim()
      if (form.classId !== props.editing.classId) patch.classId = form.classId
      await api.put(`/api/v1/admin/students/${props.editing.id}`, patch)
      savedId = props.editing.id
    } else {
      const created = await api.post<StudentRow>('/api/v1/admin/students', {
        studentNo: form.studentNo.trim(),
        name: form.name.trim(),
        classId: form.classId
      })
      savedId = created.id
    }
    emit('update:open', false)
    emit('saved', savedId)
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog :model-value="open" :title="title" width="440px" @update:model-value="emit('update:open', $event)">
    <el-form label-width="70px">
      <el-form-item label="学号">
        <el-input v-model="form.studentNo" :disabled="!!editing" maxlength="32" />
      </el-form-item>
      <el-form-item label="姓名">
        <el-input v-model="form.name" maxlength="64" />
      </el-form-item>
      <el-form-item label="班级">
        <el-select v-model="form.classId" filterable placeholder="选择班级" style="width: 100%">
          <el-option v-for="c in classes" :key="c.id" :label="`${c.name}（${c.code}）`" :value="c.id" />
        </el-select>
      </el-form-item>
      <p v-if="editing" class="tip">改动班级视为转班，会写一条审计记录。</p>
    </el-form>
    <template #footer>
      <el-button @click="emit('update:open', false)">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.tip {
  font-size: 12px;
  color: #909399;
}
</style>
