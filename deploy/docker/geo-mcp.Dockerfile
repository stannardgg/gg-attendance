# 不写 # syntax=docker/dockerfile:1：避免国内网络向 Docker Hub 拉取 frontend 镜像 EOF 失败。
# =====================================================================
# Geo MCP 镜像（CR-030 / CR-031）
# =====================================================================
# 预装锁版本的 supergateway 与 osm-mcp，避免容器每次启动时 `npx -y`
# 现拉 npm 包导致的启动慢、离线失败和隐式版本漂移。
# =====================================================================
ARG REGISTRY=docker.io

FROM ${REGISTRY}/library/node:24-alpine

ARG NPM_REGISTRY=https://registry.npmmirror.com

ENV TZ=Asia/Shanghai \
    NPM_CONFIG_UPDATE_NOTIFIER=false

RUN npm install -g --registry=${NPM_REGISTRY} supergateway@4.4.0 osm-mcp@0.3.2 \
 && npm cache clean --force

EXPOSE 8811
CMD ["supergateway", "--stdio", "osm-mcp", "--outputTransport", "streamableHttp", "--port", "8811"]
