/**
 * 导航小工具。
 *
 * 移动端大量页面是「扫码 / 通知 / 刷新」直接落地的，历史栈里往往没有上一页，
 * 甚至上一页是未登录态的 /login。硬编码 `router.back()` 会把人退到登录页或直接退出站点。
 */
import { useRoute, useRouter } from 'vue-router'
import { faceReady } from '@/shared/store/auth'

/** 只允许站内相对路径，防止 ?redirect=//evil.com 之类的开放重定向。 */
export function safePath(raw: unknown, fallback = '/'): string {
  const v = Array.isArray(raw) ? raw[0] : raw
  if (typeof v !== 'string') return fallback
  if (!v.startsWith('/') || v.startsWith('//') || v.startsWith('/\\')) return fallback
  return v
}

/** 返回时不应该回到的页面：未登录态页面回去只会被守卫弹走或造成死循环。 */
const NO_BACK = /^\/(login|activate)(\/|\?|$)/

/**
 * 通用返回：
 * 1. 优先 `?from=`（路由守卫拦截时带上）；
 * 2. 其次历史栈里确有上一页且不是登录/激活页 → back；
 * 3. 否则兜底 replace 到 fallback（默认首页）。
 */
export function useSafeBack(fallback = '/') {
  const router = useRouter()
  const route = useRoute()
  return function safeBack() {
    const from = safePath(route.query.from, '')
    // 来源页若需要人脸档案而档案仍未通过审核，回去只会被守卫弹回本页，等于「返回无效」
    if (from && !(router.resolve(from).meta.requireFace && !faceReady.value)) {
      router.replace(from)
      return
    }
    const prev = window.history.state?.back as string | null | undefined
    if (prev && !NO_BACK.test(prev)) {
      router.back()
      return
    }
    router.replace(fallback)
  }
}
