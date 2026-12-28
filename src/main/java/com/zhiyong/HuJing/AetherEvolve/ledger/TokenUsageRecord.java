package com.zhiyong.HuJing.AetherEvolve.ledger;

import com.zhiyong.HuJing.AetherEvolve.pricing.PricingOutcome;

/**
 * One terminal model-call fact. Nullable usage/pricing values are intentionally preserved.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record TokenUsageRecord(
        String callId,
        long occurredAtMs,
        Long endedAtMs,
        Long durationMs,
        String providerId,
        String providerSource,
        String model,
        String feature,
        String taskId,
        String sessionId,
        String caller,
        boolean stream,
        String status,
        String errorCode,
        Long promptTokens,
        Long completionTokens,
        Long totalTokens,
        Long cachedPromptTokens,
        Long reasoningTokens,
        PricingOutcome pricing,
        String recordOrigin) {
    public TokenUsageRecord {
        if (callId == null || callId.isBlank() || model == null || model.isBlank() || status == null || status.isBlank()) {
            throw new IllegalArgumentException("token usage record requires callId, model and status");
        }
        providerId = providerId == null ? "" : providerId;
        providerSource = providerSource == null ? "" : providerSource;
        recordOrigin = recordOrigin == null || recordOrigin.isBlank() ? "live" : recordOrigin;
        pricing = pricing == null ? new PricingOutcome(PricingOutcome.USAGE_MISSING, "none", "", null, null, null, false, "") : pricing;
    }
}
