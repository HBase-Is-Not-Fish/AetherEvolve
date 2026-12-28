package com.zhiyong.HuJing.AetherEvolve.ledger;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Optional exact-match attribution/source filters for ledger views.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record TokenFilter(String providerId, String model, String taskId, String sessionId, String feature, String caller) {
    public TokenFilter {
        providerId = clean(providerId);
        model = clean(model);
        taskId = clean(taskId);
        sessionId = clean(sessionId);
        feature = clean(feature);
        caller = clean(caller);
    }

    public static TokenFilter empty() {
        return new TokenFilter(null, null, null, null, null, null);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> value = new LinkedHashMap<>();
        put(value, "providerId", providerId);
        put(value, "model", model);
        put(value, "taskId", taskId);
        put(value, "sessionId", sessionId);
        put(value, "feature", feature);
        put(value, "caller", caller);
        return value;
    }

    private static void put(Map<String, Object> target, String key, String value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private static String clean(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
