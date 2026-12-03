package com.fa.agent.api.dto;

import java.math.BigDecimal;

/**
 * 打开智能助手时的可选上下文（CR-030）。
 *
 * <p>定位由管理端在发码前采集，随 code 一起存进 Redis（60 秒），
 * 换票时交回 Agent 进程。<b>不走 URL</b>：nginx 的 access_log 会原样记录
 * query string，教师坐标不该出现在日志里——这和「JWT 不进 URL」是同一条理由。
 */
public final class AgentSsoDtos {

    private AgentSsoDtos() {
    }

    /** POST /api/v1/agent/session 的请求体；只做查询的老师可以不传。 */
    public record SessionReq(Location location) {
    }

    /**
     * 教师浏览器采集的定位。
     *
     * <p>字段非法（缺经纬度、超出范围、精度离谱）时服务端当作「未提供」，
     * 而不是回 400——一个坏坐标不该让人连助手都打不开，最多是发起签到被拒。
     */
    public record Location(BigDecimal lat, BigDecimal lng, Integer accuracyM, String coordSystem) {
    }
}
