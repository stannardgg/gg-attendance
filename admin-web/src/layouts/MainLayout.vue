<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch, type Component } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  Avatar,
  Bell,
  ChatDotRound,
  DataLine,
  Document,
  Expand,
  Fold,
  List,
  MagicStick,
  Menu as MenuIcon,
  Notebook,
  Odometer,
  Postcard,
  School,
  Setting,
  User,
  VideoPlay
} from '@element-plus/icons-vue'
import { auth, logout } from '@/shared/store/auth'
import { adminLiveStatus, ADMIN_EVENTS, onAdminChange } from '@/shared/live/adminLive'
import { pending, pendingTotal, refreshPending } from '@/shared/store/pending'

const route = useRoute()
const router = useRouter()

/* ---------------- 菜单（分组 + 图标 + 红点） ---------------- */

interface MenuItem {
  path: string
  label: string
  icon: Component
  badge?: number
}
interface MenuGroup {
  title: string
  items: MenuItem[]
}

const groups = computed<MenuGroup[]>(() => {
  const isAdmin = auth.profile?.role === 'ADMIN'
  const list: MenuGroup[] = [
    {
      title: '',
      items: [{ path: '/dashboard', label: '概览', icon: Odometer }]
    },
    {
      title: '课堂考勤',
      items: [
        { path: '/sessions/new', label: '发起签到', icon: VideoPlay },
        { path: '/sessions', label: '签到场次', icon: List },
        { path: '/attendance', label: '考勤查询', icon: DataLine },
        { path: '/appeals', label: '申诉处理', icon: ChatDotRound, badge: pending.appeals }
      ]
    },
    {
      title: '教务档案',
      items: [
        { path: '/classes', label: '班级管理', icon: School },
        { path: '/courses', label: '课程管理', icon: Notebook },
        { path: '/students', label: '学生管理', icon: User, badge: pending.studentRequests + pending.faces },
        ...(isAdmin
          ? [{ path: '/teachers', label: '教师与授权', icon: Avatar, badge: pending.teacherRequests }]
          : [])
      ]
    },
    {
      title: '智能与系统',
      items: [
        { path: '/agent', label: '智能助手', icon: MagicStick },
        ...(isAdmin
          ? [
              { path: '/audit', label: '审计日志', icon: Document },
              { path: '/config', label: '系统配置', icon: Setting }
            ]
          : [])
      ]
    }
  ]
  return list
})

/** /sessions/new 与 /sessions 是两个菜单项需要精确区分；大屏等下钻页高亮其父级菜单 */
const activePath = computed(() => {
  const parent = route.meta.parent as string | undefined
  return parent ? `/${parent}` : route.path
})

/* ---------------- 响应式：折叠侧栏 / <768px 抽屉 ---------------- */

const COLLAPSE_KEY = 'gg.admin.aside.collapsed'
const collapsed = ref(localStorage.getItem(COLLAPSE_KEY) === '1')
const width = ref(window.innerWidth)
const isMobile = computed(() => width.value < 768)
const drawerOpen = ref(false)

function onResize() {
  width.value = window.innerWidth
  if (!isMobile.value) drawerOpen.value = false
}

function toggleAside() {
  if (isMobile.value) {
    drawerOpen.value = !drawerOpen.value
    return
  }
  collapsed.value = !collapsed.value
  localStorage.setItem(COLLAPSE_KEY, collapsed.value ? '1' : '0')
}

watch(
  () => route.fullPath,
  () => {
    drawerOpen.value = false
    void refreshPending()
  }
)

/* ---------------- 面包屑 / 页面标题 ---------------- */

const crumbs = computed(() => {
  const list: { title: string; to?: string }[] = []
  const parent = route.meta.parent as string | undefined
  if (parent) {
    const resolved = router.resolve({ name: parent })
    list.push({ title: (resolved.meta.title as string) || parent, to: resolved.fullPath })
  }
  list.push({ title: (route.meta.title as string) || '' })
  return list
})

/* ---------------- 同步状态灯 / 待办铃铛 ---------------- */

const live = computed(() => {
  switch (adminLiveStatus.value) {
    case 'open':
      return { color: '#67c23a', text: '实时同步已连接' }
    case 'connecting':
      return { color: '#e6a23c', text: '正在连接实时同步…' }
    default:
      return { color: '#f56c6c', text: '实时同步已断开，正在重连；数据可手动刷新' }
  }
})

const todos = computed(() => {
  const isAdmin = auth.profile?.role === 'ADMIN'
  return [
    { label: '待处理考勤申诉', count: pending.appeals, to: '/appeals' },
    { label: '待审人脸采集', count: pending.faces, to: '/students?faceStatus=PENDING_REVIEW' },
    { label: '学生改密申请', count: pending.studentRequests, to: '/students?tab=requests' },
    ...(isAdmin
      ? [{ label: '教师资料修改申请', count: pending.teacherRequests, to: '/teachers?tab=requests' }]
      : [])
  ]
})
const bellOpen = ref(false)

function goTodo(to: string) {
  bellOpen.value = false
  router.push(to)
}

// 申诉 / 申请没有专属实时事件：学生与教师变动、窗口重新聚焦、每分钟兜底刷新
onAdminChange([ADMIN_EVENTS.STUDENT, ADMIN_EVENTS.FACE, ADMIN_EVENTS.TEACHER_SCOPE], () => void refreshPending())
let timer: number | null = null
function onVisible() {
  if (document.visibilityState === 'visible') void refreshPending()
}

/* ---------------- 个人菜单 ---------------- */

const roleText = computed(() => (auth.profile?.role === 'ADMIN' ? '管理员' : '教师'))
const displayName = computed(() => auth.profile?.name || auth.profile?.username || '')

async function onCommand(cmd: string) {
  if (cmd === 'profile') router.push('/profile')
  else if (cmd === 'logout') {
    await logout()
    ElMessage.success('已退出')
    router.replace({ name: 'login' })
  }
}

onMounted(() => {
  window.addEventListener('resize', onResize)
  document.addEventListener('visibilitychange', onVisible)
  void refreshPending()
  timer = window.setInterval(() => void refreshPending(), 60_000)
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  document.removeEventListener('visibilitychange', onVisible)
  if (timer !== null) window.clearInterval(timer)
})
</script>

<template>
  <el-container style="height: 100%">
    <el-aside v-if="!isMobile" :width="collapsed ? '64px' : '212px'" class="aside">
      <div class="brand">{{ collapsed ? '签' : '人脸签到 · 管理端' }}</div>
      <el-scrollbar>
        <el-menu :default-active="activePath" router class="menu" :collapse="collapsed" :collapse-transition="false">
          <template v-for="g in groups" :key="g.title || 'root'">
            <div v-if="g.title && !collapsed" class="group-title">{{ g.title }}</div>
            <div v-else-if="g.title" class="group-divider" />
            <el-menu-item v-for="m in g.items" :key="m.path" :index="m.path">
              <el-badge :value="m.badge || ''" :hidden="!m.badge" :max="99" type="danger" class="icon-badge">
                <el-icon><component :is="m.icon" /></el-icon>
              </el-badge>
              <template #title>
                <span>{{ m.label }}</span>
              </template>
            </el-menu-item>
          </template>
        </el-menu>
      </el-scrollbar>
    </el-aside>

    <el-drawer v-model="drawerOpen" direction="ltr" size="230px" :with-header="false" class="nav-drawer">
      <div class="drawer-body">
        <div class="brand">人脸签到 · 管理端</div>
        <el-menu :default-active="activePath" router class="menu">
          <template v-for="g in groups" :key="g.title || 'root'">
            <div v-if="g.title" class="group-title">{{ g.title }}</div>
            <el-menu-item v-for="m in g.items" :key="m.path" :index="m.path">
              <el-icon><component :is="m.icon" /></el-icon>
              <span>{{ m.label }}</span>
              <el-badge v-if="m.badge" :value="m.badge" :max="99" type="danger" style="margin-left: auto" />
            </el-menu-item>
          </template>
        </el-menu>
      </div>
    </el-drawer>

    <el-container style="min-width: 0">
      <el-header class="header">
        <div class="left">
          <el-button link class="fold" @click="toggleAside">
            <el-icon :size="20">
              <MenuIcon v-if="isMobile" />
              <Expand v-else-if="collapsed" />
              <Fold v-else />
            </el-icon>
          </el-button>
          <el-breadcrumb separator="/" class="crumbs">
            <el-breadcrumb-item v-for="(c, i) in crumbs" :key="i" :to="c.to">{{ c.title }}</el-breadcrumb-item>
          </el-breadcrumb>
        </div>

        <div class="right">
          <el-button type="primary" :icon="VideoPlay" size="default" @click="router.push('/sessions/new')">
            <span v-if="!isMobile">快速发起签到</span>
          </el-button>

          <el-tooltip :content="live.text" placement="bottom">
            <span class="live-dot" :style="{ background: live.color }" />
          </el-tooltip>

          <el-popover v-model:visible="bellOpen" placement="bottom-end" :width="260" trigger="click">
            <template #reference>
              <el-badge :value="pendingTotal || ''" :hidden="!pendingTotal" :max="99" type="danger" class="bell">
                <el-button circle :icon="Bell" />
              </el-badge>
            </template>
            <div class="todo-title">待办中心</div>
            <div v-if="!pendingTotal" class="todo-empty">暂无待处理事项 🎉</div>
            <div
              v-for="t in todos"
              :key="t.to"
              class="todo-item"
              :class="{ muted: !t.count }"
              @click="goTodo(t.to)"
            >
              <span>{{ t.label }}</span>
              <el-tag size="small" :type="t.count ? 'danger' : 'info'" round>{{ t.count }}</el-tag>
            </div>
          </el-popover>

          <el-dropdown trigger="click" @command="onCommand">
            <span class="who">
              <el-avatar :size="28" class="avatar">{{ displayName.slice(0, 1) }}</el-avatar>
              <strong v-if="!isMobile">{{ displayName }}</strong>
              <el-tag size="small" :type="auth.profile?.role === 'ADMIN' ? 'danger' : 'success'">{{ roleText }}</el-tag>
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item disabled>
                  <span v-if="auth.profile?.role === 'TEACHER'">
                    已授权 {{ auth.scope.classIds.length }} 个班级 · {{ auth.scope.courseIds.length }} 门课程
                  </span>
                  <span v-else>拥有全部班级与课程权限</span>
                </el-dropdown-item>
                <el-dropdown-item v-if="auth.profile?.role === 'TEACHER'" command="profile" divided :icon="Postcard">
                  我的资料
                </el-dropdown-item>
                <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>
      <el-main style="padding: 0">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.aside {
  background: #1f2733;
  display: flex;
  flex-direction: column;
  transition: width 0.2s;
  overflow: hidden;
}
.brand {
  color: #fff;
  font-size: 15px;
  font-weight: 600;
  padding: 18px 20px;
  letter-spacing: 0.5px;
  white-space: nowrap;
  text-align: left;
}
.aside .brand {
  flex-shrink: 0;
}
.menu {
  border-right: none;
  background: transparent;
  --el-menu-text-color: #c3cad6;
  --el-menu-hover-bg-color: #2b3545;
  --el-menu-active-color: #ffffff;
  --el-menu-bg-color: transparent;
}
.menu:not(.el-menu--collapse) {
  width: 100%;
}
.menu :deep(.el-menu-item.is-active) {
  background: #2f6feb;
}
.group-title {
  color: #7d8799;
  font-size: 12px;
  padding: 14px 20px 4px;
  letter-spacing: 1px;
}
.group-divider {
  height: 1px;
  margin: 8px 14px;
  background: #2f3a4b;
}
.icon-badge :deep(.el-badge__content) {
  top: 6px;
}
.icon-badge {
  display: inline-flex;
  margin-right: 4px;
}
.drawer-body {
  background: #1f2733;
  min-height: 100%;
}
.header {
  background: #fff;
  border-bottom: 1px solid #e8eaef;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.left,
.right {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}
.crumbs {
  white-space: nowrap;
  overflow: hidden;
}
.who {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  outline: none;
}
.avatar {
  background: #2f6feb;
  color: #fff;
}
.live-dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  display: inline-block;
  box-shadow: 0 0 0 3px rgba(0, 0, 0, 0.05);
}
.todo-title {
  font-weight: 600;
  margin-bottom: 8px;
}
.todo-empty {
  color: #909399;
  font-size: 13px;
  padding: 8px 0;
}
.todo-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 8px 6px;
  border-radius: 4px;
  cursor: pointer;
  font-size: 14px;
}
.todo-item:hover {
  background: #f2f6fc;
}
.todo-item.muted {
  color: #909399;
}
</style>
<style>
.nav-drawer .el-drawer__body {
  padding: 0;
  background: #1f2733;
}
</style>
