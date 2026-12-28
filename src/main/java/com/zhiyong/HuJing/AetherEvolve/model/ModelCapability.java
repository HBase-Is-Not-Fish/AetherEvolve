package com.zhiyong.HuJing.AetherEvolve.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record ModelCapability(String id, String ownedBy, Long contextLength, List<String> inputModalities,
                              List<String> reasoningEfforts, String defaultReasoningEffort, String status,
                              Map<String, Object> metadata) {
    public ModelCapability {
        inputModalities = inputModalities == null ? List.of() : List.copyOf(inputModalities);
        reasoningEfforts = reasoningEfforts == null ? List.of() : List.copyOf(reasoningEfforts);
        metadata = metadata == null ? new LinkedHashMap<>() : new LinkedHashMap<>(metadata);
    }
}
