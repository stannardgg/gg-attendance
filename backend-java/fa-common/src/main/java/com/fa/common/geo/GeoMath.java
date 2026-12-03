package com.fa.common.geo;

/**
 * 坐标计算与坐标系归一。
 *
 * <p><b>为什么必须归一</b>：中国大陆的 GPS 原始坐标是 WGS84，高德/腾讯地图 SDK 返回 GCJ-02，
 * 两者在同一地点相差 300~700 米——正好是「在不在签到范围内」的量级。
 * 混用不会报错，只会把学生判成「不在范围内」或把校外的人放进来。
 *
 * <p>约定：<b>入库只存 WGS84</b>，入口处按客户端声明的坐标系换算一次。
 * 换算函数用迭代反解而不是「一次近似」：一次近似的残差在 1~2 米，
 * 对标定半径 100 米级的场景够用，但迭代三行代码就能把误差压到厘米级，没有理由省。
 *
 * <p>本类不依赖 Spring，纯函数，便于单测覆盖。
 */
public final class GeoMath {

    /** 地球平均半径（IUGG 推荐值），Haversine 用它即可，没必要上椭球。 */
    private static final double EARTH_RADIUS_M = 6_371_008.8;

    /** GCJ-02 所用的克拉索夫斯基椭球参数。 */
    private static final double GCJ_A = 6_378_245.0;
    private static final double GCJ_EE = 0.006_693_421_622_965_943;

    private GeoMath() {
    }

    /**
     * 两点间大圆距离（米）。
     *
     * <p>用 Haversine 而不是平面勾股：纬度 40° 处 1° 经度只有约 85km，
     * 直接按「1°≈111km」算会在东西方向高估 30%，正好把边缘学生误判出界。
     */
    public static double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1.0, Math.sqrt(a)));
    }

    /**
     * 把客户端坐标归一到 WGS84。
     *
     * @param coordSystem WGS84 / GCJ02（大小写不敏感）；null 或未知按 WGS84 处理
     * @return {lat, lng}
     */
    public static double[] toWgs84(double lat, double lng, String coordSystem) {
        if (coordSystem != null && "GCJ02".equalsIgnoreCase(coordSystem.trim())) {
            return gcj02ToWgs84(lat, lng);
        }
        return new double[]{lat, lng};
    }

    /** GCJ-02 → WGS84，迭代反解。 */
    public static double[] gcj02ToWgs84(double lat, double lng) {
        if (outOfChina(lat, lng)) {
            return new double[]{lat, lng};
        }
        double wgsLat = lat;
        double wgsLng = lng;
        for (int i = 0; i < 3; i++) {
            double[] gcj = wgs84ToGcj02(wgsLat, wgsLng);
            wgsLat += lat - gcj[0];
            wgsLng += lng - gcj[1];
        }
        return new double[]{wgsLat, wgsLng};
    }

    /** WGS84 → GCJ-02，用于单测自校验与必要的反向展示。 */
    public static double[] wgs84ToGcj02(double lat, double lng) {
        if (outOfChina(lat, lng)) {
            return new double[]{lat, lng};
        }
        double dLat = transformLat(lng - 105.0, lat - 35.0);
        double dLng = transformLng(lng - 105.0, lat - 35.0);
        double radLat = Math.toRadians(lat);
        double magic = Math.sin(radLat);
        magic = 1 - GCJ_EE * magic * magic;
        double sqrtMagic = Math.sqrt(magic);
        dLat = (dLat * 180.0) / ((GCJ_A * (1 - GCJ_EE)) / (magic * sqrtMagic) * Math.PI);
        dLng = (dLng * 180.0) / (GCJ_A / sqrtMagic * Math.cos(radLat) * Math.PI);
        return new double[]{lat + dLat, lng + dLng};
    }

    /** 粗略判断是否在中国境外：境外不做偏移，否则会把东京的坐标也平移 500 米。 */
    public static boolean outOfChina(double lat, double lng) {
        return lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271;
    }

    private static double transformLat(double x, double y) {
        double ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y
                + 0.2 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(y * Math.PI) + 40.0 * Math.sin(y / 3.0 * Math.PI)) * 2.0 / 3.0;
        ret += (160.0 * Math.sin(y / 12.0 * Math.PI) + 320 * Math.sin(y * Math.PI / 30.0)) * 2.0 / 3.0;
        return ret;
    }

    private static double transformLng(double x, double y) {
        double ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y
                + 0.1 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(x * Math.PI) + 40.0 * Math.sin(x / 3.0 * Math.PI)) * 2.0 / 3.0;
        ret += (150.0 * Math.sin(x / 12.0 * Math.PI) + 300.0 * Math.sin(x / 30.0 * Math.PI)) * 2.0 / 3.0;
        return ret;
    }
}
