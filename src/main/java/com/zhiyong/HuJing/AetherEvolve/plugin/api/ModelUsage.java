package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record ModelUsage(Long promptTokens, Long completionTokens, Long totalTokens, Long cachedPromptTokens, Long reasoningTokens) {
}
