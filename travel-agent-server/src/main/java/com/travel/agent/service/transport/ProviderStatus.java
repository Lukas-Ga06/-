package com.travel.agent.service.transport;

/**
 * 单个 provider 的状态行。
 *
 * @param provider train / driving
 * @param status   {@link ProviderState#tag()} 的字符串，前端直接消费
 * @param hint     失败原因或补充说明；成功且无补充时为 null
 */
public record ProviderStatus(String provider, String status, String hint) {

    public static ProviderStatus of(String provider, ProviderState state, String hint) {
        return new ProviderStatus(provider, state.tag(), hint);
    }
}