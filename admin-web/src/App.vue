<template>
  <router-view />
</template>

<style>
html,
body,
#app {
  height: 100%;
  margin: 0;
}
body {
  font-family: -apple-system, BlinkMacSystemFont, 'PingFang SC', 'Microsoft YaHei', sans-serif;
  background: #f5f7fa;
  color: #1f2d3d;
}
.page {
  padding: 16px 20px 32px;
}
.page-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.page-head h2 {
  font-size: 18px;
  margin: 0;
}
.hint {
  color: #909399;
  font-size: 12px;
}
@media (max-width: 767px) {
  .page {
    padding: 12px 12px 24px;
  }
  .el-dialog {
    width: calc(100vw - 24px) !important;
    max-width: 620px;
  }
  .el-drawer {
    width: min(92vw, 560px) !important;
  }
}
</style>
