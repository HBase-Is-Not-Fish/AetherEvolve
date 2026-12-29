package com.zhiyong.HuJing.AetherEvolve.react;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpStatus;

import com.zhiyong.HuJing.AetherEvolve.ApiException;

/**
 * Bounded budgets for one ReAct run. All limits are deliberately finite so a weak or deterministic local model
 * cannot loop forever and keep consuming LLM capacity or repeating side effects.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-30
 */
public record ReActLimits(
        int maxRounds,
        int maxToolCalls,
        long timeoutMs,
        int maxReviewRounds,
        int maxReviewToolCalls,
        boolean requireReviewRecheck) {

    public static final int DEFAULT_MAX_ROUNDS = 8;
    public static final int DEFAULT_MAX_TOOL_CALLS = 12;
    public static final long DEFAULT_TIMEOUT_MS = 600_000L;
    public static final int DEFAULT_MAX_REVIEW_ROUNDS = 3;
    public static final int DEFAULT_MAX_REVIEW_TOOL_CALLS = 4;
    public static final boolean DEFAULT_REQUIRE_REVIEW_RECHECK = true;

    public ReActLimits {
        if (maxRounds < 1 || maxRounds > 50) {
            throw invalid("maxRounds必须在1..50");
        }
        if (maxToolCalls < 0 || maxToolCalls > 200) {
            throw invalid("maxToolCalls必须在0..200");
        }
        if (timeoutMs < 1000 || timeoutMs > 3_600_000) {
            throw invalid("timeoutMs必须在1000..3600000");
        }
        if (maxReviewRounds < 1 || maxReviewRounds > 10) {
            throw invalid("maxReviewRounds必须在1..10");
        }
        if (maxReviewToolCalls < 0 || maxReviewToolCalls > 50) {
            throw invalid("maxReviewToolCalls必须在0..50");
        }
    }

    public static ReActLimits defaults() {
        return new ReActLimits(DEFAULT_MAX_ROUNDS, DEFAULT_MAX_TOOL_CALLS, DEFAULT_TIMEOUT_MS,
                DEFAULT_MAX_REVIEW_ROUNDS, DEFAULT_MAX_REVIEW_TOOL_CALLS, DEFAULT_REQUIRE_REVIEW_RECHECK);
    }

    /**
     * Parse a partial limits object. Unknown keys and wrong types are rejected with 400 instead of silently ignored.
     */
    public static ReActLimits from(Object raw) {
        if (raw == null) {
            return defaults();
        }
        if (!(raw instanceof Map<?, ?> map)) {
            throw invalid("limits必须是对象");
        }
        ReActLimits defaults = defaults();
        int maxRounds = defaults.maxRounds;
        int maxToolCalls = defaults.maxToolCalls;
        long timeoutMs = defaults.timeoutMs;
        int maxReviewRounds = defaults.maxReviewRounds;
        int maxReviewToolCalls = defaults.maxReviewToolCalls;
        boolean requireReviewRecheck = defaults.requireReviewRecheck;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object value = entry.getValue();
            switch (key) {
                case "maxRounds" -> maxRounds = intValue(value, key, 1, 50);
                case "maxToolCalls" -> maxToolCalls = intValue(value, key, 0, 200);
                case "timeoutMs" -> timeoutMs = longValue(value, key, 1000, 3_600_000);
                case "maxReviewRounds" -> maxReviewRounds = intValue(value, key, 1, 10);
                case "maxReviewToolCalls" -> maxReviewToolCalls = intValue(value, key, 0, 50);
                case "requireReviewRecheck" -> {
                    if (!(value instanceof Boolean bool)) {
                        throw invalid(key + "必须为true/false");
                    }
                    requireReviewRecheck = bool;
                }
                default -> throw invalid("不支持的limits字段: " + key);
            }
        }
        return new ReActLimits(maxRounds, maxToolCalls, timeoutMs, maxReviewRounds, maxReviewToolCalls, requireReviewRecheck);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("maxRounds", maxRounds);
        result.put("maxToolCalls", maxToolCalls);
        result.put("timeoutMs", timeoutMs);
        result.put("maxReviewRounds", maxReviewRounds);
        result.put("maxReviewToolCalls", maxReviewToolCalls);
        result.put("requireReviewRecheck", requireReviewRecheck);
        return result;
    }

    private static int intValue(Object value, String key, int min, int max) {
        if (!(value instanceof Number number)) {
            throw invalid(key + "必须为整数");
        }
        double raw = number.doubleValue();
        long integral = number.longValue();
        if (!Double.isFinite(raw) || raw != Math.rint(raw) || integral < min || integral > max) {
            throw invalid(key + "必须在" + min + ".." + max);
        }
        return (int) integral;
    }

    private static long longValue(Object value, String key, long min, long max) {
        if (!(value instanceof Number number)) {
            throw invalid(key + "必须为整数");
        }
        double raw = number.doubleValue();
        long integral = number.longValue();
        if (!Double.isFinite(raw) || raw != Math.rint(raw) || integral < min || integral > max) {
            throw invalid(key + "必须在" + min + ".." + max);
        }
        return integral;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "REACT_REQUEST_INVALID", message);
    }
}
