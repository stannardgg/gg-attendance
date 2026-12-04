/**
 * 全局待办计数（顶栏铃铛 + 侧栏红点共用）。
 *
 * 聚合四类待处理事项：考勤申诉、待审人脸采集、学生改密申请、教师资料修改申请（仅管理员）。
 * 各页面处理完后调用 refreshPending() 或由 adminLive 事件驱动实时增减。
 */
import { computed, reactive } from 'vue'
import { api } from '@/shared/api/client'
import { auth } from '@/shared/store/auth'
import type { StudentRow } from '@/shared/api/types'

export const pending = reactive({
  appeals: 0,
  faces: 0,
  studentRequests: 0,
  teacherRequests: 0
})

export const pendingTotal = computed(
  () => pending.appeals + pending.faces + pending.studentRequests + pending.teacherRequests
)

async function total(path: string, query: Record<string, unknown>): Promise<number | null> {
  try {
    const data = await api.get<{ total?: number }>(path, query)
    return data.total ?? 0
  } catch {
    return null
  }
}

async function countPendingFaces(): Promise<number | null> {
  try {
    const first = await api.get<{ items: StudentRow[]; total?: number }>('/api/v1/admin/students', {
      page: 1,
      size: 100,
      status: 'ACTIVE'
    })
    let count = (first.items ?? []).filter((s) => s.faceStatus === 'PENDING_REVIEW').length
    const tot = first.total ?? 0
    const pages = Math.min(5, Math.ceil(tot / 100))
    for (let p = 2; p <= pages; p++) {
      const more = await api.get<{ items: StudentRow[] }>('/api/v1/admin/students', {
        page: p,
        size: 100,
        status: 'ACTIVE'
      })
      count += (more.items ?? []).filter((s) => s.faceStatus === 'PENDING_REVIEW').length
    }
    return count
  } catch {
    return null
  }
}

let inflight: Promise<void> | null = null

export function refreshPending(): Promise<void> {
  if (!auth.profile) return Promise.resolve()
  if (inflight) return inflight
  const isAdmin = auth.profile.role === 'ADMIN'
  inflight = (async () => {
    const [appeals, faces, students, teachers] = await Promise.all([
      total('/api/v1/admin/appeals', { status: 'PENDING', page: 1, size: 1 }),
      countPendingFaces(),
      total('/api/v1/admin/student-profile-requests', { status: 'PENDING', page: 1, size: 1 }),
      isAdmin
        ? total('/api/v1/admin/teacher-profile-requests', { status: 'PENDING', page: 1, size: 1 })
        : Promise.resolve(0)
    ])
    if (appeals !== null) pending.appeals = appeals
    if (faces !== null) pending.faces = faces
    if (students !== null) pending.studentRequests = students
    if (teachers !== null) pending.teacherRequests = teachers
  })().finally(() => {
    inflight = null
  })
  return inflight
}

export function resetPending() {
  pending.appeals = 0
  pending.faces = 0
  pending.studentRequests = 0
  pending.teacherRequests = 0
}
