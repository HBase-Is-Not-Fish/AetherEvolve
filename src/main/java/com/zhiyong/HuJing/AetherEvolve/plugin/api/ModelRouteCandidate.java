package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * One selectable provider/model target given to a ModelRouter. Candidates only describe routing metadata;
 * they never contain prompts, images, tool arguments or credentials.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public record ModelRouteCandidate(
        String providerId,
        String providerSource,
        String model,
        Long contextLength,
        boolean multimodal,
        boolean selectedForChat,
        int costStars,
        int performanceStars) {
    public ModelRouteCandidate {
        if (providerId == null || providerId.isBlank()) {
            throw new IllegalArgumentException("route candidate providerId is required");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("route candidate model is required");
        }
        providerId = providerId.trim();
        model = model.trim();
        providerSource = providerSource == null || providerSource.isBlank() ? "config" : providerSource.trim();
        if (costStars < 1 || costStars > 10) {
            throw new IllegalArgumentException("route candidate costStars must be in 1..10");
        }
        if (performanceStars < 1 || performanceStars > 10) {
            throw new IllegalArgumentException("route candidate performanceStars must be in 1..10");
        }
    }
}
