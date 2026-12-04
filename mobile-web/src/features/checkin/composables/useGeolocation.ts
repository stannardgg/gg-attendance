/**
 * 浏览器定位（CR-030）。
 *
 * 三条现实约束，决定了这个文件不能写成「一行 getCurrentPosition」：
 *
 * 1. **必须 HTTPS**。非安全上下文（http 内网 IP、部分微信内置浏览器）下
 *    `navigator.geolocation` 存在但永久失败，报错还是含糊的 PERMISSION_DENIED。
 *    所以先判 `isSecureContext`，给出可执行的提示，而不是让学生反复点「重试」。
 * 2. **精度必须回传**。GPS 在室外 5~15m、城市峡谷 30~50m、教学楼内经常上百米。
 *    只回 lat/lng 会让服务端把「定位漂到隔壁楼」当成学生真在隔壁楼。
 * 3. **坐标系必须声明**。本文件只走浏览器原生 API，按 W3C 规范返回 WGS84；
 *    若将来接微信 JS-SDK（wx.getLocation）或高德组件，拿到的是 GCJ-02，
 *    必须把 coordSystem 改成 'GCJ02' 再上传，否则会有 300~700m 的系统偏移。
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

interface Options {
  /** 超时毫秒。默认 10s：再长学生只会以为页面卡死 */
  timeoutMs?: number
  /** 允许接受缓存位置的最大年龄。默认 0，签到要的是「现在」 */
  maximumAgeMs?: number
}

export function currentPosition(opts: Options = {}): Promise<GeoFix> {
  const { timeoutMs = 10_000, maximumAgeMs = 0 } = opts

  if (typeof navigator === 'undefined' || !navigator.geolocation) {
    return Promise.reject(new GeoError('unsupported'))
  }
  // 微信内置浏览器里 isSecureContext 为 false 时，getCurrentPosition 会直接走 error 分支
  if (typeof window !== 'undefined' && window.isSecureContext === false) {
    return Promise.reject(new GeoError('insecure'))
  }

  return new Promise<GeoFix>((resolve, reject) => {
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        resolve({
          lat: pos.coords.latitude,
          lng: pos.coords.longitude,
          // 部分浏览器给 0 或 null，0 明显不可信，按「未知」处理
          accuracyM: pos.coords.accuracy ? Math.round(pos.coords.accuracy) : null,
          coordSystem: 'WGS84'
        })
      },
      (err) => {
        if (err.code === err.PERMISSION_DENIED) reject(new GeoError('denied'))
        else if (err.code === err.TIMEOUT) reject(new GeoError('timeout'))
        else reject(new GeoError('unavailable'))
      },
      { enableHighAccuracy: true, timeout: timeoutMs, maximumAge: maximumAgeMs }
    )
  })
}

/**
 * 拿不到位置时返回 null，不抛出。
 *
 * 用于「位置不是本场必填」的场景：教师没开校验时，学生拒绝授权定位
 * 不应该连签到入口都进不去。是否拦截由服务端按会话配置决定，
 * 客户端不做这个判断——否则改一次半径就要发一次版。
 */
export async function currentPositionOrNull(opts?: Options): Promise<GeoFix | null> {
  try {
    return await currentPosition(opts)
  } catch {
    return null
  }
}

/** 失败原因 → 一句学生看得懂、且知道下一步做什么的话 */
export function geoMessage(reason: GeoFailReason): string {
  switch (reason) {
    case 'unsupported':
      return '当前浏览器不支持定位，请用系统浏览器或 Chrome 打开'
    case 'insecure':
      return '当前页面不是 HTTPS，浏览器禁止定位，请联系管理员'
    case 'denied':
      return '浏览器定位权限已关闭：请点击地址栏左侧的锁形图标，把「位置」改为允许，然后点「重新定位」'
    case 'timeout':
      return '定位超时，请到窗边或室外后重试'
    default:
      return '暂时无法获取位置，请稍后重试'
  }
}
