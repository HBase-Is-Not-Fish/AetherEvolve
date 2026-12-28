package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * Cost estimate in the host's pricing currency. The host validates the returned values before recording them.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record PricingQuote(String currency, double promptCost, double completionCost, double totalCost, String note) {
    public PricingQuote {
        if (currency == null || currency.isBlank()) {
            throw new IllegalArgumentException("pricing currency is required");
        }
        if (!Double.isFinite(promptCost) || promptCost < 0
                || !Double.isFinite(completionCost) || completionCost < 0
                || !Double.isFinite(totalCost) || totalCost < 0) {
            throw new IllegalArgumentException("pricing costs must be finite and non-negative");
        }
        note = note == null ? "" : note;
    }
}
