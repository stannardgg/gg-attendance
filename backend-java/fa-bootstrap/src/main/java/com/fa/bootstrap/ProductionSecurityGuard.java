package com.fa.bootstrap;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 生产密钥与危险默认项启动自检（CR-031）。
 *
 * <p>只在 {@code APP_ENV=prod} 时检查，绝不把任何密钥明文打进日志，只指出风险项名称。
 * 默认仅输出 {@code ERROR} 告警以保持验收/CI 兼容；生产严格模式下配置
 * {@code STRICT_PROD_SECRETS=true} 即可在存在不安全默认值时拒绝启动（fail-closed）。
 */
@Component
public class ProductionSecurityGuard implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ProductionSecurityGuard.class);

    private final String appEnv;
    private final boolean strict;
    private final String jwtSecret;
    private final String internalToken;
    private final String vectorAesKey;
    private final String adminPassword;

    public ProductionSecurityGuard(
            @Value("${app.env:dev}") String appEnv,
            @Value("${app.security.strict-prod-secrets:false}") boolean strict,
            @Value("${app.jwt.secret:}") String jwtSecret,
            @Value("${app.internal.token:}") String internalToken,
            @Value("${FA_VECTOR_AES_KEY:}") String vectorAesKey,
            @Value("${app.bootstrap.admin-password:}") String adminPassword) {
        this.appEnv = appEnv;
        this.strict = strict;
        this.jwtSecret = jwtSecret;
        this.internalToken = internalToken;
        this.vectorAesKey = vectorAesKey;
        this.adminPassword = adminPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!"prod".equalsIgnoreCase(appEnv)) {
            return;
        }
        List<String> issues = evaluateIssues();
        if (issues.isEmpty()) {
            log.info("[SECURITY-CHECK] 生产环境密钥自检通过");
            return;
        }
        String summary = String.join("; ", issues);
        log.error("[SECURITY-CHECK] 检测到生产安全基线风险项：{}", summary);
        if (strict) {
            throw new IllegalStateException("STRICT_PROD_SECRETS=true 且存在不安全配置：" + summary);
        }
    }

    List<String> evaluateIssues() {
        List<String> issues = new ArrayList<>();
        if (isPlaceholder(jwtSecret)
                || jwtSecret.getBytes(StandardCharsets.UTF_8).length < 32
                || jwtSecret.contains("local-dev-only-secret")) {
            issues.add("JWT_SECRET 为默认值或长度不足 32 字节");
        }
        if (isPlaceholder(internalToken) || "dev-internal-token".equals(internalToken)) {
            issues.add("INTERNAL_TOKEN 仍为默认开发值");
        }
        if (vectorAesKey == null || vectorAesKey.isBlank()) {
            issues.add("FA_VECTOR_AES_KEY 未配置（人脸向量将明文落库）");
        }
        if ("Admin@12345".equals(adminPassword) || isPlaceholder(adminPassword)) {
            issues.add("BOOTSTRAP_ADMIN_PASSWORD 仍为默认/占位口令");
        }
        return issues;
    }

    private static boolean isPlaceholder(String v) {
        if (v == null || v.isBlank()) {
            return true;
        }
        String low = v.trim().toLowerCase();
        return low.contains("change-me") || low.contains("please-change");
    }
}
