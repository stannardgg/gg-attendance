import type { ProfileRequestRow } from '@/shared/api/types'

export interface DiffLine {
  label: string
  from: string
  to: string
}

/** 只显示真正申请了变更的字段；空串约定为「清空」，密码仅展示「申请重置」不暴露明文。 */
export function diffOfProfileRequest(row: ProfileRequestRow): DiffLine[] {
  const lines: DiffLine[] = []
  const shown = (v?: string | null) => (v === null || v === undefined || v === '' ? '—' : v)
  const target = (v?: string | null) => (v === '' ? '（清空）' : (v ?? ''))
  if (row.newUsername !== null && row.newUsername !== undefined) {
    lines.push({ label: '用户名', from: shown(row.oldUsername), to: target(row.newUsername) })
  }
  if (row.newName !== null && row.newName !== undefined) {
    lines.push({ label: '姓名', from: shown(row.oldName), to: target(row.newName) })
  }
  if (row.newDepartment !== null && row.newDepartment !== undefined) {
    lines.push({ label: '院系', from: shown(row.oldDepartment), to: target(row.newDepartment) })
  }
  if (row.newTitle !== null && row.newTitle !== undefined) {
    lines.push({ label: '职称', from: shown(row.oldTitle), to: target(row.newTitle) })
  }
  if (row.passwordChange) {
    lines.push({ label: '登录密码', from: '••••••', to: '（申请重置）' })
  }
  return lines
}
