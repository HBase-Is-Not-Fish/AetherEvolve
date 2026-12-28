package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * Usage facts handed to a pricing policy. Missing token values stay null and must not be treated as zero.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record PricingRequest(
        String currency,
        String providerId,
        String providerSource,
        String model,
        Long promptTokens,
        Long completionTokens,
        Long totalTokens,
        Long cachedPromptTokens,
        Long reasoningTokens) {
    public PricingRequest {
        currency = currency == null ? "" : currency;
        providerId = providerId == null ? "" : providerId;
        providerSource = providerSource == null ? "" : providerSource;
        model = model == null ? "" : model;
    }
}
