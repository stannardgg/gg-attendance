/**
 * 教师端定位采集（CR-030）。
 *
 * 与移动端 `features/checkin/composables/useGeolocation.ts` 刻意各存一份：
 * 两个前端是独立构建、独立部署的产物，跨包共享会把移动端的 Vant 依赖拖进管理端。
 * 逻辑保持同构 —— 改坐标口径时两边必须一起改，注释里互相指路。
 *
 * 教师端只做一件事：取一次锚点（会话的圆心）。精度要求比学生端更严：
 * 圆心偏 50m，半径 200m 的围栏就有四分之一的面积是错的。
 */

export type CoordSystem = 'WGS84' | 'GCJ02'

export interface GeoFix {
  lat: number
  lng: number
  accuracyM: number | null
  coordSystem: CoordSystem
}

export type GeoFailReason = 'unsupported' | 'insecure' | 'denied' | 'timeout' | 'unavailable'

export class GeoError extends Error {
  constructor(public readonly reason: GeoFailReason) {
    super(reason)
    this.name = 'GeoError'
  }
}

export function currentPosition(timeoutMs = 10_000): Promise<GeoFix> {
  if (typeof navigator === 'undefined' || !navigator.geolocation) {
    return Promise.reject(new GeoError('unsupported'))
  }
  if (typeof window !== 'undefined' && window.isSecureContext === false) {
    return Promise.reject(new GeoError('insecure'))
  }
  return new Promise<GeoFix>((resolve, reject) => {
    navigator.geolocation.getCurrentPosition(
      (pos) => resolve({
        lat: pos.coords.latitude,
        lng: pos.coords.longitude,
        accuracyM: pos.coords.accuracy ? Math.round(pos.coords.accuracy) : null,
        coordSystem: 'WGS84'
      }),
      (err) => {
        if (err.code === err.PERMISSION_DENIED) reject(new GeoError('denied'))
        else if (err.code === err.TIMEOUT) reject(new GeoError('timeout'))
        else reject(new GeoError('unavailable'))
      },
      { enableHighAccuracy: true, timeout: timeoutMs, maximumAge: 0 }
    )
  })
}

export function geoMessage(reason: GeoFailReason): string {
  switch (reason) {
    case 'unsupported':
      return '当前浏览器不支持定位，请换 Chrome / Edge 打开管理端'
    case 'insecure':
      return '管理端不是 HTTPS，浏览器禁止定位。请通过 https 域名访问，或手机热点下用 localhost'
    case 'denied':
      return '定位权限被拒绝，请在浏览器地址栏的权限设置里允许本站获取位置'
    case 'timeout':
      return '定位超时。台式机没有 GPS 时请到窗边，或改用手机浏览器登录管理端'
    default:
      return '暂时无法获取位置，请稍后重试'
  }
}
