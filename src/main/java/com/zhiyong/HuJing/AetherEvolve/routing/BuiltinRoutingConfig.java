package com.zhiyong.HuJing.AetherEvolve.routing;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Persistent configuration of the built-in default complexity router. The tier targets themselves are not hard-coded
 * here: they come from each discovered model's user-registered cost/performance stars (cheapest for simple requests,
 * strongest for complex requests), so the same sample works for one source with several models or many sources.
 * Only the complexity thresholds and intent keywords live in this file.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public record BuiltinRoutingConfig(
        boolean enabled,
        int maxSimpleChars,
        int maxSimpleMessages,
        boolean complexIfTools,
        boolean complexIfImages,
        List<String> complexKeywords) {
    public BuiltinRoutingConfig {
        if (maxSimpleChars < 1 || maxSimpleChars > 1_000_000) {
            throw new IllegalArgumentException("maxSimpleChars must be in 1..1000000");
        }
        if (maxSimpleMessages < 1 || maxSimpleMessages > 1000) {
            throw new IllegalArgumentException("maxSimpleMessages must be in 1..1000");
        }
        List<String> normalized = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        if (complexKeywords != null) {
            if (complexKeywords.size() > 100) {
                throw new IllegalArgumentException("complexKeywords supports at most 100 entries");
            }
            for (String keyword : complexKeywords) {
                if (keyword == null || keyword.isBlank()) {
                    throw new IllegalArgumentException("complexKeywords entries must be non-blank strings");
                }
                String trimmed = keyword.trim();
                if (trimmed.length() > 64) {
                    throw new IllegalArgumentException("complexKeywords entries must be at most 64 characters");
                }
                if (seen.add(trimmed)) {
                    normalized.add(trimmed);
                }
            }
        }
        complexKeywords = List.copyOf(normalized);
    }

    public static BuiltinRoutingConfig defaults() {
        return new BuiltinRoutingConfig(
                true,
                2000,
                6,
                true,
                true,
                List.of("分析", "设计", "证明", "推理", "规划", "比较", "对比", "架构", "重构", "优化", "排查", "调试", "实现",
                        "详细说明", "一步一步", "step by step", "analyze", "analyse", "design", "prove", "reason", "plan",
                        "architecture", "refactor", "optimize", "debug", "implement", "compare", "strategy", "trade-off"));
    }
}
