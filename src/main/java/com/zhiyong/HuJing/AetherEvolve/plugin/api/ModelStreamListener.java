package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * Optional incremental callbacks while a streamed ModelProvider response is being assembled.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public interface ModelStreamListener {
    ModelStreamListener NOOP = new ModelStreamListener() {
    };

    default void onTextDelta(String delta) {
    }

    default void onReasoningDelta(String delta) {
    }

    default void onToolCallDelta(int index, String id, String name, String argumentsDelta) {
    }
}
