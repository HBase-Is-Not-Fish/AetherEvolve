package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * The target selected by a ModelRouter. It must equal the request's defaultTarget or match one of its candidates.
 * reason is recorded as routing metadata and must not contain prompts, images or credentials.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public record ModelRouteDecision(String providerId, String model, String reason) {
    public ModelRouteDecision {
        if (providerId == null || providerId.isBlank() || model == null || model.isBlank()) {
            throw new IllegalArgumentException("route decision providerId/model is required");
        }
        providerId = providerId.trim();
        model = model.trim();
        reason = reason == null ? "" : reason.trim();
        if (reason.length() > 500) {
            reason = reason.substring(0, 500);
        }
    }
}
