package com.zhiyong.HuJing.AetherEvolve.pricing;

/**
 * One ordered built-in price rule. Provider IDs and model patterns support '*' as wildcard.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record PricingRule(String providerId, String modelPattern, double promptPerMillion, double completionPerMillion, String note) {
    public PricingRule {
        providerId = providerId == null || providerId.isBlank() ? "*" : providerId.trim();
        modelPattern = modelPattern == null || modelPattern.isBlank() ? "*" : modelPattern.trim();
        note = note == null ? "" : note;
        if (providerId.length() > 128 || modelPattern.length() > 128 || note.length() > 500) {
            throw new IllegalArgumentException("pricing rule text is too long");
        }
        if (!Double.isFinite(promptPerMillion) || promptPerMillion < 0
                || !Double.isFinite(completionPerMillion) || completionPerMillion < 0) {
            throw new IllegalArgumentException("pricing rates must be finite and non-negative");
        }
    }
}
