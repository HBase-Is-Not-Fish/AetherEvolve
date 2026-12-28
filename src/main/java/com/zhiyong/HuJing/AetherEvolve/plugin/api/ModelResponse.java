package com.zhiyong.HuJing.AetherEvolve.plugin.api;

import java.util.ArrayList;
import java.util.List;

/**
 * Normalized model reply. content/reasoningContent may be null when the model only emits tool calls.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record ModelResponse(String id, String model, String provider, List<ModelChoice> choices, ModelUsage usage) {
    public ModelResponse {
        choices = choices == null ? List.of() : List.copyOf(new ArrayList<>(choices));
    }
}
