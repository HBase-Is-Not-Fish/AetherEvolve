package com.zhiyong.HuJing.AetherEvolve.plugin.api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI-compatible model request. Messages/tools keep the standard JSON shapes (including multimodal content parts).
 * options carries every additional OpenAI-compatible request option without an artificial whitelist.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record ModelRequest(
        String model,
        List<Map<String, Object>> messages,
        List<Map<String, Object>> tools,
        Object toolChoice,
        boolean stream,
        Map<String, Object> options) {

    public ModelRequest {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("model is required");
        }
        messages = messages == null ? List.of() : List.copyOf(new ArrayList<>(messages));
        tools = tools == null ? null : List.copyOf(new ArrayList<>(tools));
        options = options == null ? Map.of() : new LinkedHashMap<>(options);
    }
}
