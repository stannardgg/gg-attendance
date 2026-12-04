<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, messageOf } from '@/shared/api/client'
import { ADMIN_EVENTS, onAdminChange } from '@/shared/live/adminLive'
import type { ClassRow, CourseRow, ScopeRow, TeacherRow } from '@/shared/api/types'

const props = defineProps<{
  open: boolean
  teacher: TeacherRow | null
}>()

const emit = defineEmits<{
  (e: 'update:open', v: boolean): void
  (e: 'changed'): void
}>()

const scopes = ref<ScopeRow[]>([])
const scopeLoading = ref(false)
const classes = ref<ClassRow[]>([])
const courses = ref<CourseRow[]>([])
const newScope = reactive({
  scopeType: 'CLASS' as 'CLASS' | 'COURSE',
  scopeId: undefined as number | undefined
})

const options = computed(() =>
  newScope.scopeType === 'CLASS'
    ? classes.value.map((c) => ({ id: c.id, label: `${c.name}（${c.code}）` }))
    : courses.value.map((c) => ({ id: c.id, label: `${c.name}（${c.code}）` }))
)

async function loadScopes() {
  if (!props.teacher) return
  scopeLoading.value = true
  try {
    const list = await api.get<ScopeRow[]>('/api/v1/admin/teacher-scopes', { teacherId: props.teacher.id })
    scopes.value = list ?? []
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    scopeLoading.value = false
  }
}

async function ensureOrgData() {
  if (classes.value.length && courses.value.length) return
  try {
    const [cls, crs] = await Promise.all([
      api.get<{ items: ClassRow[] }>('/api/v1/admin/classes', { size: 200, status: 'ACTIVE' }),
      api.get<{ items: CourseRow[] }>('/api/v1/admin/courses', { size: 200, status: 'ACTIVE' })
    ])
    classes.value = cls.items ?? []
    courses.value = crs.items ?? []
  } catch {
    /* 只影响新建下拉 */
  }
}

watch(
  () => props.open,
  (v) => {
    if (!v) return
    newScope.scopeType = 'CLASS'
    newScope.scopeId = undefined
    void Promise.all([loadScopes(), ensureOrgData()])
  }
)

onAdminChange(ADMIN_EVENTS.TEACHER_SCOPE, () => {
  if (props.open) void loadScopes()
})

async function addScope() {
  if (!props.teacher || !newScope.scopeId) {
    ElMessage.warning('请选择要授权的班级或课程')
    return
  }
  try {
    await api.post('/api/v1/admin/teacher-scopes', {
      teacherId: props.teacher.id,
      scopeType: newScope.scopeType,
      scopeId: newScope.scopeId
    })
    newScope.scopeId = undefined
    await loadScopes()
    emit('changed')
    ElMessage.success('已授权')
  } catch (err) {
    ElMessage.error(messageOf(err))
  }
}

async function removeScope(row: ScopeRow) {
  try {
    await ElMessageBox.confirm(
      `撤销「${row.teacherName || ''}」对「${row.scopeName || row.scopeId}」的授权吗？撤销后该教师立即看不到这部分数据。`,
      '撤销授权',
      { type: 'warning' }
    )
  } catch {
    return
  }
  try {
    await api.del(`/api/v1/admin/teacher-scopes/${row.id}`)
    await loadScopes()
    emit('changed')
    ElMessage.success('已撤销')
  } catch (err) {
    ElMessage.error(messageOf(err))
  }
}
</script>

<template>
  <el-drawer
    :model-value="open"
    :title="`授权范围 · ${teacher?.name || ''}`"
    size="560px"
    @update:model-value="emit('update:open', $event)"
  >
    <div class="scope-add">
      <el-radio-group v-model="newScope.scopeType" @change="newScope.scopeId = undefined">
        <el-radio-button value="CLASS">班级</el-radio-button>
        <el-radio-button value="COURSE">课程</el-radio-button>
      </el-radio-group>
      <el-select v-model="newScope.scopeId" filterable placeholder="选择对象" style="flex: 1">
        <el-option v-for="o in options" :key="o.id" :label="o.label" :value="o.id" />
      </el-select>
      <el-button type="primary" @click="addScope">授权</el-button>
    </div>
    <p class="hint" style="margin: 8px 0 12px">
      课程的「开课教师」保存时会自动在这里生成授权（CR-027），可在此撤销；班级「负责教师」仅是归属标注。教师看不到数据时，也可在这里手动添加授权。
    </p>

    <el-table :data="scopes" v-loading="scopeLoading" size="small">
      <el-table-column label="类型" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="row.scopeType === 'CLASS' ? 'primary' : 'success'">
            {{ row.scopeType === 'CLASS' ? '班级' : '课程' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="scopeName" label="名称" min-width="140">
        <template #default="{ row }">{{ row.scopeName || `#${row.scopeId}` }}</template>
      </el-table-column>
      <el-table-column label="授权时间" width="160">
        <template #default="{ row }">{{ (row.createdAt || '').replace('T', ' ').slice(0, 16) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="80">
        <template #default="{ row }">
          <el-button link type="danger" @click="removeScope(row)">撤销</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty description="还没有授权，该教师登录后看不到任何班级与课程" />
      </template>
    </el-table>
  </el-drawer>
</template>

<style scoped>
.scope-add {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
}
.hint {
  font-size: 12px;
  color: #909399;
}
</style>
