/// <reference types="vite/client" />
declare module '*.vue' {
  import type { DefineComponent } from 'vue'
  const component: DefineComponent<{}, {}, any>
  export default component
}

interface ImportMetaEnv {
  readonly VITE_API_BASE?: string
  readonly VITE_FACE_BASE?: string
  /** 人脸告知书第 8 条的个人信息保护联系方式（教务处/负责人及电话），由业主在部署时填写 */
  readonly VITE_PRIVACY_CONTACT?: string
}
