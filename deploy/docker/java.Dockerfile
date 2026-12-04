# 不写 # syntax=docker/dockerfile:1：它会让 buildkit 去 Docker Hub 拉 frontend 镜像，
# 国内网络下经常 EOF 直接失败。三份 Dockerfile 都只用内置指令，不需要新版 frontend。
# =====================================================================
# Java 后端镜像（WP-12）
# =====================================================================
# 构建上下文是**仓库根**，因为 fa-bootstrap 会把 ../../db/migration 复制进
# classpath（DDL 只有一处）；只拷 backend-java 会导致 jar 里没有迁移脚本。
#
# 多阶段：builder 里跑 mvn package，运行镜像只留 JRE + jar。
# REGISTRY 可换国内镜像源（见 deploy/.env.example 的 DOCKER_REGISTRY）。
# =====================================================================
ARG REGISTRY=docker.io

FROM ${REGISTRY}/library/maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build

# 国内网络直连 Maven Central / Flyway 私服易触发 TLS 握手中断（Remote host terminated the handshake）；
# 默认走阿里云公共仓库镜像（与 agent-service 的阿里云 PyPI 对称），需要官方源时可传
# --build-arg MAVEN_MIRROR_URL=https://repo.maven.apache.org/maven2 覆盖。
ARG MAVEN_MIRROR_URL=https://maven.aliyun.com/repository/public
RUN mkdir -p /root/.m2 \
 && printf '%s\n' \
      '<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">' \
      '  <mirrors>' \
      '    <mirror>' \
      '      <id>maven-mirror</id>' \
      '      <mirrorOf>external:*</mirrorOf>' \
      "      <url>${MAVEN_MIRROR_URL}</url>" \
      '    </mirror>' \
      '  </mirrors>' \
      '</settings>' > /root/.m2/settings.xml

# 先拷 POM，让依赖下载层可缓存（源码改动不会击穿这一层）。
# 多模块项目先以空包 install 走完整个 reactor（跳过测试依赖与无意义的 site/report 插件树），
# 并对偶发的 502 / TLS 抖动做自动续传重试，最后清掉本仓库占位产物，只保留外部依赖缓存。
COPY backend-java/pom.xml backend-java/
COPY backend-java/fa-common/pom.xml backend-java/fa-common/
COPY backend-java/fa-infra/pom.xml backend-java/fa-infra/
COPY backend-java/fa-org/pom.xml backend-java/fa-org/
COPY backend-java/fa-auth/pom.xml backend-java/fa-auth/
COPY backend-java/fa-checkin/pom.xml backend-java/fa-checkin/
COPY backend-java/fa-agent/pom.xml backend-java/fa-agent/
COPY backend-java/fa-system/pom.xml backend-java/fa-system/
COPY backend-java/fa-bootstrap/pom.xml backend-java/fa-bootstrap/
RUN for i in 1 2 3; do \
      mvn -B -ntp -U -f backend-java/pom.xml \
        -Daether.connector.http.retryHandler.count=5 \
        -Daether.connector.http.retryHandler.serviceUnavailable=429,500,502,503,504 \
        -Dmaven.wagon.http.retryHandler.count=5 \
        -Dmaven.test.skip=true -Djacoco.skip=true -Dspring-boot.repackage.skip=true \
        install && break; \
      if [ "$i" -eq 3 ]; then exit 1; fi; \
      sleep 3; \
    done \
 && rm -rf /root/.m2/repository/com/fa backend-java/*/target backend-java/target

COPY backend-java/ backend-java/
COPY db/ db/
RUN for i in 1 2 3; do \
      mvn -B -ntp -U -f backend-java/pom.xml \
        -Daether.connector.http.retryHandler.count=5 \
        -Daether.connector.http.retryHandler.serviceUnavailable=429,500,502,503,504 \
        -Dmaven.wagon.http.retryHandler.count=5 \
        -Dmaven.test.skip=true -Djacoco.skip=true \
        package && break; \
      if [ "$i" -eq 3 ]; then exit 1; fi; \
      sleep 3; \
    done

FROM ${REGISTRY}/library/eclipse-temurin:17-jre-jammy
WORKDIR /app

# curl 只用于容器健康检查（compose healthcheck），镜像体积代价可接受
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl tzdata \
 && rm -rf /var/lib/apt/lists/*

COPY --from=build /build/backend-java/fa-bootstrap/target/fa-bootstrap-*.jar /app/app.jar

ENV TZ=Asia/Shanghai \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC"

EXPOSE 8080
# exec 保证 java 是 PID 1，docker stop 能收到 SIGTERM（application.yml 已开 graceful shutdown）
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
