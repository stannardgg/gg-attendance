<script setup lang="ts">
import { onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, ApiError, messageOf } from '@/shared/api/client'
import { auth, loadMe, logout } from '@/shared/store/auth'
import type { TeacherRow } from '@/shared/api/types'
import TeacherFormDialog from './components/TeacherFormDialog.vue'
import TeacherProfileRequestTab from './components/TeacherProfileRequestTab.vue'
import TeacherScopeDrawer from './components/TeacherScopeDrawer.vue'

const router = useRouter()

const loading = ref(false)
const rows = ref<TeacherRow[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const query = reactive({ keyword: '' })
const tab = ref<'teachers' | 'requests'>('teachers')
const pendingCount = ref(0)
const reqTabRef = ref<InstanceType<typeof TeacherProfileRequestTab> | null>(null)

const dialog = reactive({ open: false, editing: null as TeacherRow | null })
const drawer = reactive({ open: false, teacher: null as TeacherRow | null })

async function explainDenied(): Promise<void> {
  await loadMe()
  if (auth.profile?.role === 'ADMIN') return
  const who = auth.profile
    ? `${auth.profile.name || auth.profile.username}（${auth.profile.role === 'TEACHER' ? '教师' : '学生'}）`
    : '当前账号'
  ElMessage.error(`${who} 没有教师管理权限，请用管理员账号重新登录`)
  await logout()
  router.replace({ name: 'login', query: { redirect: '/teachers' } })
}

async function load() {
  loading.value = true
  try {
    const data = await api.get<{ items: TeacherRow[]; total: number }>('/api/v1/admin/teachers', {
      page: page.value,
      size: size.value,
      keyword: query.keyword
    })
    rows.value = data.items ?? []
    total.value = data.total ?? 0
  } catch (err) {
    if (err instanceof ApiError && err.code === 'FA-1003') {
      await explainDenied()
      return
    }
    ElMessage.error(messageOf(err))
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  return load()
}

function openCreate() {
  dialog.editing = null
  dialog.open = true
}

function openEdit(row: TeacherRow) {
  dialog.editing = row
  dialog.open = true
}

function openScopes(row: TeacherRow) {
  drawer.teacher = row
  drawer.open = true
}

async function remove(row: TeacherRow) {
  try {
    await ElMessageBox.confirm(
      `确定删除「${row.name}」吗？已授权 ${row.classCount} 个班级、${row.courseCount} 门课程，删除后这些授权一并失效。`,
      '删除教师',
      { type: 'warning' }
    )
  } catch {
    return
  }
  try {
    await api.del(`/api/v1/admin/teachers/${row.id}`)
    ElMessage.success('已删除')
    await load()
  } catch (err) {
    ElMessage.error(messageOf(err))
  }
}

function onTabChange(name: string | number) {
  if (name === 'requests') reqTabRef.value?.ensureLoaded()
}

function applyTabFromQuery() {
  if (router.currentRoute.value.query.tab === 'requests' && tab.value !== 'requests') {
    tab.value = 'requests'
    reqTabRef.value?.ensureLoaded()
  }
}
watch(() => router.currentRoute.value.query.tab, applyTabFromQuery)

onMounted(async () => {
  applyTabFromQuery()
  await load()
  await reqTabRef.value?.loadPendingCount()
})
</script>

<template>
  <div class="page">
    <div class="page-head">
      <h2>教师与授权</h2>
      <el-button v-if="tab === 'teachers'" type="primary" @click="openCreate">新建教师</el-button>
    </div>

    <el-card shadow="never">
      <el-tabs v-model="tab" @tab-change="onTabChange">
        <el-tab-pane name="teachers" label="教师列表">
          <div class="filters">
            <el-input
              v-model="query.keyword"
              placeholder="姓名 / 工号"
              clearable
              style="width: 200px"
              @keyup.enter="search"
            />
            <el-button type="primary" @click="search">查询</el-button>
            <span class="hint">新建教师的角色恒为 TEACHER，本页不提供角色字段（§8.2）。</span>
          </div>

          <el-table :data="rows" v-loading="loading">
            <el-table-column prop="teacherNo" label="登录用户名" width="140" />
            <el-table-column prop="name" label="姓名" width="110" />
            <el-table-column prop="department" label="院系" min-width="150">
              <template #default="{ row }">{{ row.department || '—' }}</template>
            </el-table-column>
            <el-table-column prop="title" label="职称" width="110">
              <template #default="{ row }">{{ row.title || '—' }}</template>
            </el-table-column>
            <el-table-column prop="classCount" label="授权班级" width="100" />
            <el-table-column prop="courseCount" label="授权课程" width="100" />
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="row.status === 'ACTIVE' ? 'success' : 'info'">
                  {{ row.status === 'ACTIVE' ? '正常' : '已停用' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="220" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" @click="openScopes(row)">授权范围</el-button>
                <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
                <el-button link type="danger" @click="remove(row)">删除</el-button>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="还没有教师，先建一个教师账号" />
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
            <span>账号与资料申请</span>
            <el-badge
              v-if="pendingCount"
              :value="pendingCount"
              :max="99"
              type="danger"
              style="margin-left: 6px; vertical-align: 1px"
            />
          </template>
          <TeacherProfileRequestTab
            ref="reqTabRef"
            @pending-change="pendingCount = $event"
            @changed="load"
            @denied="explainDenied"
          />
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <TeacherFormDialog v-model:open="dialog.open" :editing="dialog.editing" @saved="load" />
    <TeacherScopeDrawer v-model:open="drawer.open" :teacher="drawer.teacher" @changed="load" />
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
.hint {
  font-size: 12px;
  color: #909399;
}
</style>
