<script setup lang="ts">
/**
 * 智能助手（§8.2 / D6）。
 *
 * 不把 JWT 放进 URL：先换一次性 code（60 秒、单次消费），
 * 让 Streamlit 自己拿 code 去 /internal/agent/sso/exchange 换会话 token。
 * iframe 被安全头拦时降级为新标签页（§11.1）。
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, messageOf } from '@/shared/api/client'
import { currentPosition, GeoError, geoMessage, type GeoFix } from '@/shared/utils/geolocation'
import type { AgentCode } from '@/shared/api/types'

const agentUrl = ref('')
const loaded = ref(false)
const blocked = ref(false)
const connecting = ref(false)
// CR-030：助手发起的签到要用教师当前位置做围栏圆心。
// Streamlit 自己拿不到 GPS，只能在打开它之前由管理端采集，随发码请求提交。
const geo = ref<GeoFix | null>(null)
const geoError = ref('')
let watchdog: number | undefined

const src = computed(() => agentUrl.value)

const quickQuestions = [
  '今天有哪些签到',
  '导出近两天考勤记录',
  '有哪些待处理申诉',
  '本周各班出勤率是多少',
  '帮我给计算机 2024 级 1 班发起高等数学（上）签到'
]

async function captureFix(): Promise<GeoFix | null> {
  try {
    const fix = await currentPosition(6000)
    geo.value = fix
    geoError.value = ''
    return fix
  } catch (err) {
    geo.value = null
    geoError.value = err instanceof GeoError ? geoMessage(err.reason) : '暂时无法获取位置'
    return null
  }
}

/** 先定位再换一枚新的一次性 code，返回可直接加载的助手 URL。 */
async function issueUrl(question?: string): Promise<string> {
  // 先定位再换 code：code 只有 60 秒，等 GPS 回来再申请才不会在慢设备上过期
  const fix = await captureFix()
  // 定位随发码请求提交，由服务端随 code 暂存、换票时交回 Streamlit。
  // 不拼进 URL：nginx 的 access_log 会原样记录 query string。
  const data = await api.post<AgentCode>('/api/v1/agent/session', fix ? {
    location: {
      lat: fix.lat,
      lng: fix.lng,
      accuracyM: fix.accuracyM,
      coordSystem: fix.coordSystem
    }
  } : undefined)
  // 服务端给的是 /agent/?code=...，追加 q 让 Streamlit 直接把这句话发出去
  const url = new URL(data.agentUrl, location.origin)
  if (question) url.searchParams.set('q', question)
  return url.toString()
}

async function connect(question?: string) {
  connecting.value = true
  loaded.value = false
  blocked.value = false
  window.clearTimeout(watchdog)
  try {
    agentUrl.value = await issueUrl(question)
    // 8 秒还没 onload，基本可以判定被 X-Frame-Options / CSP 拦了
    watchdog = window.setTimeout(() => {
      if (!loaded.value) blocked.value = true
    }, 8000)
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    connecting.value = false
  }
}

/**
 * 新标签页必须现换一枚 code：iframe 加载时已经把 agentUrl 里的单次 code 消费掉了，
 * 直接复用同一个 URL 在新标签页必报令牌失效。
 * 为避开弹窗拦截器，先同步打开空白页（仍处于点击手势内），拿到新 URL 后再跳转。
 */
async function openNewTab() {
  const win = window.open('about:blank', '_blank')
  try {
    const url = await issueUrl()
    if (win) {
      win.opener = null
      win.location.href = url
    } else {
      ElMessage.warning('浏览器拦截了新标签页，请允许本站弹出窗口后重试')
    }
  } catch (err) {
    win?.close()
    ElMessage.error(messageOf(err))
  }
}

async function ask(q: string) {
  // 快捷问句要换新 code 重载 iframe，会清空已有对话：已加载过会话时先确认
  if (loaded.value) {
    try {
      await ElMessageBox.confirm('发送快捷问句会重新开启对话，当前对话记录将被清空。是否继续？', '重新开始对话', {
        type: 'warning',
        confirmButtonText: '继续',
        cancelButtonText: '取消'
      })
    } catch {
      return
    }
  }
  await connect(q)
}

onMounted(() => {
  connect()
})

onBeforeUnmount(() => {
  window.clearTimeout(watchdog)
})
</script>

<template>
  <div class="page agent-page">
    <div class="page-head">
      <h2>智能助手</h2>
      <div class="ops">
        <el-tag v-if="geo" size="small" type="success" effect="plain">
          定位已就绪{{ geo.accuracyM != null ? ` ±${geo.accuracyM}m` : '' }}
        </el-tag>
        <el-tag v-else-if="geoError" size="small" type="warning" effect="plain">无定位</el-tag>
        <el-tag v-if="loaded" size="small" type="success" effect="plain">已连接 · 会话有效</el-tag>
        <el-tag v-else-if="connecting || agentUrl" size="small" type="info" effect="plain">连接中…</el-tag>
        <el-button size="small" :loading="connecting" @click="connect()">重新连接</el-button>
        <el-button size="small" @click="openNewTab">新标签页打开</el-button>
      </div>
    </div>

    <el-alert
      v-if="geoError"
      type="warning"
      show-icon
      :closable="false"
      style="margin-bottom: 10px"
    >
      未获取到定位（{{ geoError }}）。助手发起的签到需要位置校验，没有定位会被拒绝；
      可点「重新连接」重试，或改用「发起签到」页手动定位。
    </el-alert>

    <div class="quick">
      <span class="label">快捷问句</span>
      <el-tag
        v-for="q in quickQuestions"
        :key="q"
        class="q"
        size="large"
        effect="plain"
        @click="ask(q)"
      >
        {{ q }}
      </el-tag>
      <span class="hint">点一下会重新开启对话并直接发问，不需要模型也能跑通只读查询。</span>
    </div>

    <el-alert
      v-if="blocked"
      type="warning"
      show-icon
      :closable="false"
      style="margin-bottom: 10px"
    >
      嵌入被浏览器的安全策略拦住了。<el-link type="primary" @click="openNewTab">在新标签页打开</el-link>
      即可正常使用（nginx 侧需移除 X-Frame-Options，见 §12.3）。
    </el-alert>

    <div class="frame-wrap">
      <div v-if="!agentUrl" class="placeholder" v-loading="connecting">正在换取一次性凭证…</div>
      <iframe
        v-else
        :src="src"
        class="frame"
        title="智能助手"
        referrerpolicy="no-referrer"
        @load="loaded = true"
      />
    </div>
  </div>
</template>

<style scoped>
.agent-page {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}
.ops {
  display: flex;
  align-items: center;
  gap: 8px;
}
.quick {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}
.quick .label {
  font-size: 13px;
  color: #606266;
}
.quick .q {
  cursor: pointer;
}
.quick .hint {
  font-size: 12px;
  color: #a8abb2;
}
.frame-wrap {
  flex: 1 1 auto;
  min-height: 420px;
  border: 1px solid #e4e7ed;
  border-radius: 8px;
  overflow: hidden;
  background: #fff;
}
.frame {
  width: 100%;
  height: 100%;
  border: 0;
  display: block;
}
.placeholder {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #909399;
  font-size: 14px;
}
</style>
