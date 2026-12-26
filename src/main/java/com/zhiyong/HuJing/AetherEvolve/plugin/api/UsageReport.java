package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public record UsageReport(String provider, String model, Long inputTokens, Long outputTokens, String unit, boolean estimated) {
}
