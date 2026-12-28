package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * A replaceable pricing strategy. Token observation stays in core; how to estimate cost is pluggable.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public interface PricingPolicy {
    PricingPolicyDescriptor descriptor();

    PricingQuote quote(PricingRequest request) throws Exception;
}
