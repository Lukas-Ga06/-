package com.travel.agent.util;

/**
 * 地理距离工具：全仓唯一的 haversine 实现（统计里程与路线降级共用）。
 *
 * <p>口径：球面大圆距离，地球半径 6371km，输入为 WGS-84 经纬度；结果是**直线距离估算**，
 * 不是道路距离，不含绕行与地形。展示时必须标注「估算」（见 capability-boundaries §1.6）。
 */
public final class GeoUtils {

    private static final double EARTH_RADIUS_KM = 6371.0;

    private GeoUtils() {
    }

    /** 两点间球面距离（km）；参数相同返回 0 */
    public static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return EARTH_RADIUS_KM * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}