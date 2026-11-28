package com.travel.agent.llm;

import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;

/**
 * 大模型「运行态」：记录**最近一次真实调用**的成败，与「配置里有没有 Key」分离。
 *
 * <p>为什么需要它（V2.2 验收 P5）：{@code llmConfigured} 只说明配置里读到了 Key，
 * 实际可能 100% 失败（配额用尽、Key 失效、网络不通）；验收报告里就出现过
 * 「LLM 全失败但状态页仍报 llmConfigured=true」的自报失真。状态接口用
 * {@link #verified()} 如实回答「上一次真实调用到底成没成」。
 *
 * <p>为什么状态放这里而不是直接查 {@link LlmProperties}：{@code DelegatingLlmClient}
 * 是所有调用方实际注入的唯一入口（真实模型、配额闸门、降级都在它里面），
 * 在它的出口处记录一次即可覆盖全部调用路径，且不改变任何既有降级行为。
 *
 * <p>并发语义：{@code volatile} 保存最近一次结果即可——状态页只需要「最新快照」，
 * 多次并发调用之间的先后不要求严格线性化；未调用过（{@code null}）时 {@link #verified()} 为 false。
 *
 * <p>时间戳口径（P0 运维可见性）：{@link #lastSuccessAt()} / {@link #lastFailureAt()} 各自是
 * 一个独立写入的 {@code volatile} 引用，只回答「最近一次成功/失败发生在什么时候」，不构成可撕裂的成对状态；
 * 进程启动后从未发生的那一种保持 {@code null}，绝不拿 0 或当前时间伪装成「刚验证过」。
 */
@Component
public class LlmRuntimeStatus {

    /** null = 本次进程还没有发生过调用；TRUE/FALSE = 最近一次调用的结果 */
    private volatile Boolean lastCallSucceeded;

    /** 最近一次真实调用成功的时间；从未成功为 null（不与失败时间成对维护） */
    private volatile OffsetDateTime lastSuccessAt;
    /** 最近一次真实调用失败的时间；从未失败为 null */
    private volatile OffsetDateTime lastFailureAt;

    /** 记录一次成功（拿到非空模型输出） */
    public void recordSuccess() {
        lastCallSucceeded = Boolean.TRUE;
        lastSuccessAt = OffsetDateTime.now();
    }

    /** 记录一次失败（模型不可用 / 配额拒绝 / 调用异常 / 空输出） */
    public void recordFailure() {
        lastCallSucceeded = Boolean.FALSE;
        lastFailureAt = OffsetDateTime.now();
    }

    /** 最近一次真实调用是否成功；从未调用或最近一次失败都为 false */
    public boolean verified() {
        return Boolean.TRUE.equals(lastCallSucceeded);
    }

    /** 最近一次真实调用成功的时间（带偏移）；从未成功为 null */
    public OffsetDateTime lastSuccessAt() {
        return lastSuccessAt;
    }

    /** 最近一次真实调用失败的时间（带偏移）；从未失败为 null */
    public OffsetDateTime lastFailureAt() {
        return lastFailureAt;
    }
}
