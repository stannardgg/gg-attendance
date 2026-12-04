/**
 * 学生端 WebSocket：订阅"老师发起了签到"。
 *
 * 只有两条事件（EVT_SESSION_STARTED / EVT_SESSION_CLOSED），所以不引任何库：
 * 一个重连退避 + 一个心跳足够。浏览器 WS 不能设请求头，JWT 只能走 query（契约已登记）。
 *
 * 手机息屏 / 切后台 / 掉线再恢复后，浏览器会静默冻结定时器甚至断掉连接，
 * 退避次数也可能已用完。所以监听 visibilitychange 与 online，恢复时：
 * 先静默续期 JWT（access 可能已过期，否则重连只会 401），再重置退避并立刻重连。
 */
import { getRefreshToken, getToken, refreshAccessToken } from '@/shared/api/client'

export interface SessionEvent {
  type: 'EVT_SESSION_STARTED' | 'EVT_SESSION_CLOSED'
  data?: { sessionId?: number; title?: string; className?: string; courseName?: string }
}

type Handler = (e: SessionEvent) => void

export class NoticeSocket {
  private ws: WebSocket | null = null
  private retry = 0
  private closed = false
  private timer: number | undefined
  private ping: number | undefined
  private resuming = false

  /**
   * @param onEvent  业务事件回调
   * @param onResume 页面恢复可见 / 网络恢复后回调，调用方可借机补拉一次数据
   */
  constructor(
    private readonly onEvent: Handler,
    private readonly onResume?: () => void
  ) {
    document.addEventListener('visibilitychange', this.onVisible)
    window.addEventListener('online', this.onOnline)
  }

  private onVisible = () => {
    if (!document.hidden) void this.resume()
  }
  private onOnline = () => void this.resume()

  private isOpen() {
    return this.ws !== null && (this.ws.readyState === WebSocket.OPEN || this.ws.readyState === WebSocket.CONNECTING)
  }

  private async resume() {
    if (this.closed || this.resuming) return
    this.resuming = true
    try {
      // access 过期但 refresh 还在：先换新，避免重连带着死令牌
      if (!getToken() && getRefreshToken()) await refreshAccessToken()
      if (this.closed) return
      if (!this.isOpen()) {
        window.clearTimeout(this.timer)
        this.retry = 0
        this.connect()
      }
      this.onResume?.()
    } finally {
      this.resuming = false
    }
  }

  connect() {
    const token = getToken()
    if (!token || this.closed) return
    if (this.isOpen()) return
    const proto = location.protocol === 'https:' ? 'wss' : 'ws'
    const url = `${proto}://${location.host}/api/v1/mobile/ws?token=${encodeURIComponent(token)}`
    try {
      this.ws = new WebSocket(url)
    } catch {
      this.schedule()
      return
    }
    this.ws.onopen = () => {
      this.retry = 0
      // 心跳：教室 WiFi 的 NAT 超时很短，不发心跳会被静默断开
      window.clearInterval(this.ping)
      this.ping = window.setInterval(() => this.ws?.readyState === 1 && this.ws.send('{"type":"ping"}'), 25000)
    }
    this.ws.onmessage = (evt) => {
      let msg: any
      try {
        msg = JSON.parse(evt.data)
      } catch {
        return
      }
      const type = msg?.type ?? msg?.event
      if (type === 'EVT_SESSION_STARTED' || type === 'EVT_SESSION_CLOSED') {
        this.onEvent({ type, data: msg.data ?? msg })
      }
    }
    this.ws.onclose = () => {
      window.clearInterval(this.ping)
      this.schedule()
    }
    this.ws.onerror = () => this.ws?.close()
  }

  private schedule() {
    if (this.closed) return
    // 退避用完不再硬撑：交给 visibilitychange / online 恢复时重置重连
    if (this.retry >= 6) return
    this.retry += 1
    window.clearTimeout(this.timer)
    this.timer = window.setTimeout(async () => {
      // 重连前保证令牌可用：access 到期后 getToken() 为空，connect 会直接放弃
      if (!getToken() && getRefreshToken()) await refreshAccessToken()
      this.connect()
    }, Math.min(1000 * 2 ** this.retry, 20000))
  }

  close() {
    this.closed = true
    document.removeEventListener('visibilitychange', this.onVisible)
    window.removeEventListener('online', this.onOnline)
    window.clearTimeout(this.timer)
    window.clearInterval(this.ping)
    this.ws?.close()
    this.ws = null
  }
}
