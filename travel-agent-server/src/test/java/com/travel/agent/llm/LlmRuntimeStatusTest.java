package com.travel.agent.llm;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** P5：最近一次真实调用状态的轻量记录器（未调用过 = 未验证），并记录成功/失败发生的时间。 */
class LlmRuntimeStatusTest {

    @Test
    void notVerifiedBeforeAnyCall() {
        assertThat(new LlmRuntimeStatus().verified()).isFalse();
    }

    @Test
    void followsTheLatestCallResult() {
        LlmRuntimeStatus status = new LlmRuntimeStatus();
        status.recordSuccess();
        assertThat(status.verified()).isTrue();
        status.recordFailure();
        assertThat(status.verified()).isFalse();
        status.recordSuccess();
        assertThat(status.verified()).isTrue();
    }

    @Test
    void neverFabricatesTimestampsForCallsThatDidNotHappen() {
        LlmRuntimeStatus status = new LlmRuntimeStatus();

        // 从未调用：两个时间戳都必须是 null（不拿 0 / 当前时间伪装成「刚验证过」）
        assertThat(status.lastSuccessAt()).isNull();
        assertThat(status.lastFailureAt()).isNull();
    }

    @Test
    void recordsSuccessAndFailureTimestampsIndependently() {
        LlmRuntimeStatus status = new LlmRuntimeStatus();
        OffsetDateTime before = OffsetDateTime.now().minusSeconds(1);

        status.recordSuccess();

        assertThat(status.lastSuccessAt()).isAfter(before).isBefore(OffsetDateTime.now().plusSeconds(1));
        assertThat(status.lastFailureAt()).as("成功不能伪造一条失败时间").isNull();
        // 带偏移（本机 Asia/Shanghai 下是 +08:00），不是裸 epoch 毫秒
        assertThat(status.lastSuccessAt().getOffset())
                .isEqualTo(OffsetDateTime.now().getOffset());

        OffsetDateTime firstSuccess = status.lastSuccessAt();
        status.recordFailure();

        assertThat(status.verified()).isFalse();
        assertThat(status.lastFailureAt()).isNotNull();
        // 失败不清掉「上一次成功」的时间：状态页要同时回答「最近成功」与「最近失败」
        assertThat(status.lastSuccessAt()).isEqualTo(firstSuccess);
    }
}