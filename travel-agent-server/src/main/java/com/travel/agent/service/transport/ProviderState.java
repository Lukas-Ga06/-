package com.travel.agent.service.transport;

/**
 * 外部数据源在一次交通对比里的状态。
 *
 * <p>词表与方案 §3.7 一致：{@code not_configured}（没配）→ {@code not_called}（配了但本次没调用）
 * → {@code available} / {@code no_results} / {@code unavailable} / {@code error}。
 * 关键区分：{@code no_results} 是「查过了，就是没有」，{@code unavailable} 是「服务不可用」；
 * 两者对用户的下一步动作完全不同，不能合并成「失败」。
 */
public enum ProviderState {
    NOT_CONFIGURED("not_configured"),
    NOT_CALLED("not_called"),
    AVAILABLE("available"),
    NO_RESULTS("no_results"),
    UNAVAILABLE("unavailable"),
    ERROR("error");

    private final String tag;

    ProviderState(String tag) {
        this.tag = tag;
    }

    /** 对外（JSON / 前端）使用的稳定字符串，不跟随枚举改名 */
    public String tag() {
        return tag;
    }
}