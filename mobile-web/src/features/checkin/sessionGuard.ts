/**
 * 点击进行中场次前的统一前置判断（首页 / 签到入口页共用）。
 * 返回 true 表示可以继续进入签到；false 表示已在这里给出提示或跳转。
 */
import { showToast } from 'vant'
import type { Router } from 'vue-router'
import type { ActiveSession } from '@/shared/api/types'

export function canEnterSession(s: ActiveSession, router: Router): boolean {
  // 已提交待处理申诉 → 本场不可再参与（后端 join 亦以 FA-5001 拒绝）
  if (s.appealStatus === 'PENDING') {
    showToast('你已提交本次申诉')
    return false
  }
  if (s.myStatus === 'PRESENT' || s.myStatus === 'LATE') {
    showToast('这场你已经签过了')
    return false
  }
  // 识别失败已达上限（CR-023）：签到这条路已锁死（join 会以 FA-3005 拒绝），
  // 唯一有意义的动作是申诉，所以直接带去申诉页。文案按业主验收口径。
  if ((s.retryLeft ?? 3) <= 0) {
    showToast({ message: '超过三次识别失败，联系管理员', duration: 2200 })
    router.push(`/appeal/${s.sessionId}`)
    return false
  }
  return true
}
