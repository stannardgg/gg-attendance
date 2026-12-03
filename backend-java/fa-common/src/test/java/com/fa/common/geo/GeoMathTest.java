package com.fa.common.geo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 坐标换算与距离的单测。
 *
 * <p>这些断言的意义：坐标系混用不会抛异常，只会静默偏移 300~700 米。
 * 把一个已知点对钉死在测试里，才能防止「某次重构把乘法写成加法」这类事故。
 */
class GeoMathTest {

    @Test
    @DisplayName("同一点距离为 0，纬度 1 度约 111km")
    void distanceBasics() {
        assertThat(GeoMath.distanceMeters(39.9042, 116.4074, 39.9042, 116.4074)).isZero();
        // 纬度方向 1 度 ≈ 111.2km（子午线弧长），允许 1km 误差
        assertThat(GeoMath.distanceMeters(39.0, 116.4, 40.0, 116.4))
                .isCloseTo(111_195, within(1_000.0));
    }

    @Test
    @DisplayName("短距离：同一点偏移 0.001 度经度，北京纬度约 85m")
    void shortDistance() {
        double d = GeoMath.distanceMeters(39.9042, 116.4074, 39.9042, 116.4084);
        // cos(39.9°) × 111320 × 0.001 ≈ 85.4m；这是 200m 围栏的核心量级
        assertThat(d).isCloseTo(85.4, within(2.0));
    }

    @Test
    @DisplayName("GCJ-02 → WGS84 往返误差小于 1 米")
    void gcjRoundTrip() {
        double lat = 39.9042;
        double lng = 116.4074;
        double[] gcj = GeoMath.wgs84ToGcj02(lat, lng);
        // 北京地区偏移应在 300~700m 量级；若为 0 说明偏移函数没生效
        assertThat(GeoMath.distanceMeters(lat, lng, gcj[0], gcj[1]))
                .isBetween(300.0, 700.0);

        double[] back = GeoMath.gcj02ToWgs84(gcj[0], gcj[1]);
        assertThat(GeoMath.distanceMeters(lat, lng, back[0], back[1])).isLessThan(1.0);
    }

    @Test
    @DisplayName("境外坐标不做偏移（东京）")
    void outOfChinaUntouched() {
        double[] out = GeoMath.gcj02ToWgs84(35.6762, 139.6503);
        assertThat(out[0]).isEqualTo(35.6762);
        assertThat(out[1]).isEqualTo(139.6503);
    }

    @Test
    @DisplayName("toWgs84 按声明处理：WGS84 原样返回，GCJ02 才换算")
    void normalizeByDeclaredSystem() {
        double lat = 39.9042;
        double lng = 116.4074;
        double[] wgs = GeoMath.toWgs84(lat, lng, "WGS84");
        assertThat(wgs[0]).isEqualTo(lat);
        assertThat(wgs[1]).isEqualTo(lng);

        double[] converted = GeoMath.toWgs84(lat, lng, "gcj02");
        assertThat(GeoMath.distanceMeters(lat, lng, converted[0], converted[1]))
                .isBetween(300.0, 700.0);

        // 未知值按 WGS84 处理，不抛错——客户端坐标系五花八门，拒绝会误伤
        double[] unknown = GeoMath.toWgs84(lat, lng, "BD09");
        assertThat(unknown[0]).isEqualTo(lat);
    }
}
