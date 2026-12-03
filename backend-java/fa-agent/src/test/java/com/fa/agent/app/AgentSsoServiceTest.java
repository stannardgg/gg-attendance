package com.fa.agent.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fa.agent.api.dto.AgentSsoDtos;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 教师定位的入口收敛（CR-030）。
 *
 * <p>这段逻辑的失败模式不是报错，而是「悄悄把一个坏坐标变成围栏圆心」——
 * 圆心错 300 米，半径 200 米的围栏就基本失效了。所以非法值必须降级成「没传」。
 */
class AgentSsoServiceTest {

    @Test
    @DisplayName("合法定位按 WGS84 原样带上")
    void keepsValidFix() {
        Map<String, Object> fix = AgentSsoService.sanitize(new AgentSsoDtos.Location(
                new BigDecimal("39.9042"), new BigDecimal("116.4074"), 25, null));
        assertEquals(new BigDecimal("39.9042"), fix.get("lat"));
        assertEquals(new BigDecimal("116.4074"), fix.get("lng"));
        assertEquals(25, fix.get("accuracyM"));
        assertEquals("WGS84", fix.get("coordSystem"));
    }

    @Test
    @DisplayName("GCJ02 保留声明，交给 LocationGate 归一")
    void keepsDeclaredCoordSystem() {
        Map<String, Object> fix = AgentSsoService.sanitize(new AgentSsoDtos.Location(
                new BigDecimal("39.9"), new BigDecimal("116.4"), null, "gcj02"));
        assertEquals("GCJ02", fix.get("coordSystem"));
        assertNull(fix.get("accuracyM"));
    }

    @Test
    @DisplayName("缺经纬度或超出范围的坐标一律当作没传")
    void dropsInvalidFix() {
        assertNull(AgentSsoService.sanitize(null));
        assertNull(AgentSsoService.sanitize(new AgentSsoDtos.Location(
                null, new BigDecimal("116.4"), 25, "WGS84")));
        assertNull(AgentSsoService.sanitize(new AgentSsoDtos.Location(
                new BigDecimal("91"), new BigDecimal("116.4"), 25, "WGS84")));
        assertNull(AgentSsoService.sanitize(new AgentSsoDtos.Location(
                new BigDecimal("39.9"), new BigDecimal("-181"), 25, "WGS84")));
    }

    @Test
    @DisplayName("离谱精度丢弃，不影响其它字段")
    void dropsAbsurdAccuracy() {
        Map<String, Object> fix = AgentSsoService.sanitize(new AgentSsoDtos.Location(
                new BigDecimal("39.9"), new BigDecimal("116.4"), 200_000, "WGS84"));
        assertEquals(new BigDecimal("39.9"), fix.get("lat"));
        assertNull(fix.get("accuracyM"));
    }
}
