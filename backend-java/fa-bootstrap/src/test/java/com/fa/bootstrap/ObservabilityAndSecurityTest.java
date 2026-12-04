package com.fa.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

class ObservabilityAndSecurityTest {

    @Test
    @DisplayName("PrometheusEndpoint 能把 Counter/Gauge/Timer 渲染成 0.0.4 文本")
    void prometheusEndpointFormatsMeters() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        registry.counter("fa.checkin.commit.total", "status", "PRESENT").increment(3);
        registry.gauge("fa.test.gauge", 12);

        String body = new PrometheusEndpoint(registry).scrape();
        assertThat(body).contains("# TYPE fa_checkin_commit_total counter");
        assertThat(body).contains("fa_checkin_commit_total{status=\"PRESENT\"} 3");
        assertThat(body).contains("fa_test_gauge 12");
    }

    @Test
    @DisplayName("严格模式下 prod 存在默认密钥或空向量密钥时拒绝启动；合规后放行")
    void securityGuardEnforcesStrictProdSecrets() {
        ProductionSecurityGuard bad = new ProductionSecurityGuard(
                "prod", true, "local-dev-only-secret-please-change-0123456789",
                "dev-internal-token", "", "Admin@12345");
        assertThat(bad.evaluateIssues()).hasSize(4);
        assertThatThrownBy(() -> bad.run(new DefaultApplicationArguments()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("STRICT_PROD_SECRETS");

        ProductionSecurityGuard ok = new ProductionSecurityGuard(
                "prod", true, "0123456789abcdef0123456789abcdef",
                "prod-internal-random-token", "base64-key-placeholder", "StrongPass!987");
        assertThat(ok.evaluateIssues()).isEmpty();
        ok.run(new DefaultApplicationArguments());
    }
}
