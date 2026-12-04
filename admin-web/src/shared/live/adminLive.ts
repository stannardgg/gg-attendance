/**
 * 管理端实时变更通道（/api/v1/admin/live）。
 *
 * 后端在数据库事务提交后广播轻量事件 `{type, scope, serverTime}`（不含数据本体），
 * 本模块维持一条全局 WebSocket 连接，把事件分发给当前挂载页面的订阅者；
 * 页面收到后（默认 300ms 合并）刷新自己的列表，数据权限仍由 GET 接口的
 * DataScope 把关——与大屏 SessionLiveView 的私有连接互不干扰。
 *
 * 连接生命周期挂在登录态上：loadMe 成功后 ensureAdminLive()，logout 时
 * closeAdminLive()。断线自动重连（指数退避，封顶 30s）；握手被拒（1008）
 * 时先走一次静默续期换新令牌，换不出（未登录/refresh 失效）就停止重连，
 * 等下一次登录成功重新拉起——避免无令牌裸连打爆后端。
 */
import { getCurrentScope, onScopeDispose, ref, readonly } from 'vue'
import { getToken, refreshAccessToken } from '@/shared/api/client'

/** 与后端 AdminChangeEvent 的常量保持一一对应（契约 java-api.yaml x-websocket-events） */
export const ADMIN_EVENTS = {
  CLASS: 'EVT_CLASS_CHANGED',
  STUDENT: 'EVT_STUDENT_CHANGED',
  COURSE: 'EVT_COURSE_CHANGED',
  COURSE_GRANT: 'EVT_COURSE_GRANT_CHANGED',
  TEACHER_SCOPE: 'EVT_TEACHER_SCOPE_CHANGED',
  FACE: 'EVT_FACE_CHANGED'
} as const

export type AdminChangeType = (typeof ADMIN_EVENTS)[keyof typeof ADMIN_EVENTS]

export interface AdminChangeEvent {
  type: string
  scope: string
  serverTime: string
}

type Handler = (event: AdminChangeEvent) => void

const RECONNECT_MAX_MS = 30_000

interface Subscription {
  types: Set<string>
  handler: Handler
  debounceMs: number
  timer: number | null
}

const subscribers = new Set<Subscription>()
let ws: WebSocket | null = null
let reconnectTimer: number | null = null
let reconnectDelay = 1000
/** 登录态要求连接存在；logout 置 false 后停止一切重连 */
let desired = false
type ConnState = 'idle' | 'connecting' | 'open'
let state: ConnState = 'idle'

/** 响应式连接状态：顶栏「同步状态灯」直接绑定它。 */
const stateRef = ref<ConnState>('idle')
export const adminLiveStatus = readonly(stateRef)
function setState(next: ConnState) {
  state = next
  stateRef.value = next
}

function wsUrl(token: string): string {
  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
  return `${proto}//${location.host}/api/v1/admin/live?token=${encodeURIComponent(token)}`
}

async function connect(): Promise<void> {
  if (!desired || state !== 'idle') return
  let token = getToken()
  if (!token) {
    // WS 重连发生在后台，没有 401 会触发续期：掉线重连前自己换一把新 access，
    // 否则过期令牌的握手永远 1008，形成重连风暴
    token = await refreshAccessToken()
    if (!token) return
  }
  setState('connecting')
  try {
    ws = new WebSocket(wsUrl(token))
  } catch {
    setState('idle')
    scheduleReconnect()
    return
  }
  ws.onopen = () => {
    setState('open')
    reconnectDelay = 1000 // 连上就重置退避
  }
  ws.onmessage = (ev) => {
    let data: AdminChangeEvent
    try {
      data = JSON.parse(ev.data as string)
    } catch {
      return
    }
    if (!data || typeof data.type !== 'string' || !data.type.startsWith('EVT_')) return
    dispatch(data)
  }
  ws.onclose = (ev) => {
    ws = null
    setState('idle')
    if (!desired) return
    if (ev.code === 1008) {
      // 握手鉴权失败：令牌无效/已登出。静默续期一次，换不出就不再重试
      void (async () => {
        const fresh = await refreshAccessToken()
        if (fresh) scheduleReconnect()
      })()
      return
    }
    scheduleReconnect()
  }
  ws.onerror = () => {
    // onclose 一定随后触发，交给 onclose 统一处理
  }
}

function scheduleReconnect() {
  if (!desired || reconnectTimer !== null) return
  reconnectTimer = window.setTimeout(() => {
    reconnectTimer = null
    reconnectDelay = Math.min(reconnectDelay * 2, RECONNECT_MAX_MS)
    void connect()
  }, reconnectDelay)
}

function dispatch(event: AdminChangeEvent) {
  for (const sub of [...subscribers]) {
    if (!sub.types.has(event.type)) continue
    if (sub.debounceMs <= 0) {
      sub.handler(event)
      continue
    }
    if (sub.timer !== null) window.clearTimeout(sub.timer)
    sub.timer = window.setTimeout(() => {
      sub.timer = null
      sub.handler(event)
    }, sub.debounceMs)
  }
}

/** 登录态就绪后调用（幂等）：已在连/在连中则直接返回。 */
export function ensureAdminLive(): void {
  desired = true
  void connect()
}

/** 登出时调用：停掉重连并关闭连接；订阅保留（页面卸载时自行清理）。 */
export function closeAdminLive(): void {
  desired = false
  if (reconnectTimer !== null) {
    window.clearTimeout(reconnectTimer)
    reconnectTimer = null
  }
  if (ws) {
    try {
      ws.close(1000, 'logout')
    } catch {
      /* 已关闭 */
    }
    ws = null
  }
  setState('idle')
}

/** 调试用：当前连接状态。 */
export function adminLiveState(): ConnState {
  return state
}

/**
 * 订阅变更事件。types 传单个或数组；handler 默认 300ms debounce——
 * 一次转班会产生「学生变了 + 两个班变了」等多个事件，列表刷新合并成一次。
 * 在 setup 作用域内调用时随组件卸载自动退订，无需手动清理。
 */
export function onAdminChange(
  types: AdminChangeType | AdminChangeType[] | string | string[],
  handler: Handler,
  options: { debounceMs?: number } = {}
): () => void {
  const sub: Subscription = {
    types: new Set(Array.isArray(types) ? types : [types]),
    handler,
    debounceMs: options.debounceMs ?? 300,
    timer: null
  }
  subscribers.add(sub)
  const unsubscribe = () => {
    if (sub.timer !== null) {
      window.clearTimeout(sub.timer)
      sub.timer = null
    }
    subscribers.delete(sub)
  }
  if (getCurrentScope()) onScopeDispose(unsubscribe)
  return unsubscribe
}
