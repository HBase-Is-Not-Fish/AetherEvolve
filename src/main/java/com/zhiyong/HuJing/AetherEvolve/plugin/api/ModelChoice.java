package com.zhiyong.HuJing.AetherEvolve.plugin.api;

import java.util.ArrayList;
import java.util.List;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record ModelChoice(int index, String role, String content, String reasoningContent, String finishReason, List<ModelToolCall> toolCalls) {
    public ModelChoice {
        role = role == null ? "assistant" : role;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(new ArrayList<>(toolCalls));
    }
}
