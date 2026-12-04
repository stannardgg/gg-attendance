<script setup lang="ts">
// 微信内置浏览器全局引导：扫码最常从微信进来，摄像头页在微信内必挂，
// 所以在站点入口就把人引导到外部浏览器（软提示，可关闭继续浏览）。
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import WeChatGuard from '@/shared/components/WeChatGuard.vue'

const route = useRoute()
// 只有一级页面（待签到 / 考勤记录 / 我的）显示底部导航；采集、申诉等二级页自带顶栏
const showTab = computed(() => route.meta.tab === true)
</script>

<template>
  <div class="app-shell" :class="{ tabbed: showTab }">
    <router-view v-slot="{ Component }">
      <component :is="Component" />
    </router-view>
  </div>

  <van-tabbar v-if="showTab" route fixed safe-area-inset-bottom>
    <van-tabbar-item replace to="/" icon="clock-o">待签到</van-tabbar-item>
    <van-tabbar-item replace to="/records" icon="notes-o">考勤记录</van-tabbar-item>
    <van-tabbar-item replace to="/me" icon="user-o">我的</van-tabbar-item>
  </van-tabbar>
  <WeChatGuard />
</template>

<style>
:root {
  --page-bg: #f7f8fa;
  /* 全站状态语义色：迟到属「警示」而非「成功」，驳回/失败统一红 */
  --gg-success: #07c160;
  --gg-warning: #ff976a;
  --gg-danger: #ee0a24;
  --gg-info: #1989fa;
  --gg-muted: #969799;
}
html,
body,
#app {
  height: 100%;
  margin: 0;
}
body {
  font-family: -apple-system, BlinkMacSystemFont, 'PingFang SC', 'Helvetica Neue', sans-serif;
  background: var(--page-bg);
  color: #323233;
  -webkit-tap-highlight-color: transparent;
}
.app-shell {
  min-height: 100%;
}
.page {
  min-height: 100%;
  padding: 12px 14px calc(20px + env(safe-area-inset-bottom));
  box-sizing: border-box;
  /* 通栏提示条与卡片统一贴 14px 边距：去掉 inset 卡片自带的 16px 外边距，消除左右错位 */
  --van-cell-group-inset-padding: 0;
}
/* 底部导航 50px + 安全区，给页面留出位置，避免内容被盖住 */
.tabbed .page {
  padding-bottom: calc(66px + env(safe-area-inset-bottom));
}
.page .van-notice-bar {
  border-radius: 8px;
}
.card-gap {
  margin-bottom: 12px;
}
.muted {
  color: #969799;
  font-size: 12px;
}
.center {
  display: flex;
  align-items: center;
  justify-content: center;
}
</style>
