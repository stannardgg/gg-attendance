/**
 * 跨标签页身份同步。
 *
 * 令牌存在 Cookie 里，`window.storage` 事件对 Cookie 永远不会触发，
 * 所以改用 BroadcastChannel：登录 / 退出时广播，其他标签页收到后重新拉 /auth/me
 * 并纠正路由；另外在标签页重新可见时校验 Cookie 里的令牌主体（JWT sub），
 * 兜住「广播丢失 / 浏览器冻结后台标签」的情况。
 */
import type { Router } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getRefreshToken, getToken } from '@/shared/api/client'
import { auth, loadMe } from '@/shared/store/auth'

const CHANNEL = 'gg-admin-auth'
const TAB_ID = Math.random().toString(36).slice(2)

type AuthMessage = { type: 'auth-changed'; from: string }

let channel: BroadcastChannel | null = null
/** 本页当前认定的令牌主体；与 Cookie 不一致说明别的标签页换了账号 */
let knownSubject: string | null = null

/** 解 JWT payload 里的 sub；不是 JWT 或解不出来时返回 null（此时跳过指纹校验） */
function subjectOf(token: string | null): string | null {
  if (!token) return null
  const part = token.split('.')[1]
  if (!part) return null
  try {
    const json = atob(part.replace(/-/g, '+').replace(/_/g, '/'))
    const payload = JSON.parse(json)
    return payload?.sub != null ? String(payload.sub) : null
  } catch {
    return null
  }
}

function cookieSubject(): string | null {
  return subjectOf(getToken()) ?? subjectOf(getRefreshToken())
}

/** 本页登录 / 退出后调用：通知其他标签页，并刷新本页认定的身份指纹。 */
export function broadcastAuthChange() {
  knownSubject = cookieSubject()
  try {
    channel?.postMessage({ type: 'auth-changed', from: TAB_ID } satisfies AuthMessage)
  } catch {
    /* 通道已关闭：下一次 visibilitychange 校验会兜底 */
  }
}

export function initAuthSync(router: Router) {
  knownSubject = cookieSubject()

  async function resync() {
    const route = router.currentRoute.value
    const before = auth.profile?.id
    await loadMe()
    knownSubject = cookieSubject()
    if (!auth.profile) {
      if (route.name !== 'login') {
        ElMessage.warning('登录状态已失效，请重新登录')
        router.replace({ name: 'login', query: { redirect: route.fullPath } })
      }
      return
    }
    const roles = route.meta.roles as string[] | undefined
    if (roles && !roles.includes(auth.profile.role)) {
      ElMessage.warning(`登录账号已在其他标签页切换为「${auth.profile.name || auth.profile.username}」，已回到概览`)
      router.replace({ name: 'dashboard' })
      return
    }
    if (route.name === 'login') {
      // 别的标签页已登录：登录页没必要继续停着
      const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/dashboard'
      router.replace(redirect)
      return
    }
    if (before !== undefined && before !== auth.profile.id) {
      ElMessage.info(`当前账号已切换为「${auth.profile.name || auth.profile.username}」`)
    }
  }

  if (typeof BroadcastChannel !== 'undefined') {
    channel = new BroadcastChannel(CHANNEL)
    channel.onmessage = (e: MessageEvent<AuthMessage>) => {
      if (e.data?.type !== 'auth-changed' || e.data.from === TAB_ID) return
      void resync()
    }
  }

  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState !== 'visible') return
    const subject = cookieSubject()
    const loggedOutElsewhere = !!auth.profile && !getToken() && !getRefreshToken()
    const switchedElsewhere = subject !== null && knownSubject !== null && subject !== knownSubject
    if (loggedOutElsewhere || switchedElsewhere) void resync()
  })
}
