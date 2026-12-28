package com.zhiyong.HuJing.AetherEvolve.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Optional host-side attribution for a model call. It is never forwarded to the upstream model.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record ModelAttribution(String taskId, String sessionId, String feature, String caller) {
    public ModelAttribution {
        taskId = clean(taskId);
        sessionId = clean(sessionId);
        feature = clean(feature) == null ? "model-chat" : clean(feature);
        caller = clean(caller) == null ? "AetherEvolve" : clean(caller);
    }

    public static ModelAttribution direct() {
        return new ModelAttribution(null, null, "model-chat", "AetherEvolve");
    }

    public Map<String, Object> toMap() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("taskId", taskId);
        result.put("sessionId", sessionId);
        result.put("feature", feature);
        result.put("caller", caller);
        return result;
    }

    private static String clean(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > 128 ? trimmed.substring(0, 128) : trimmed;
    }
}
