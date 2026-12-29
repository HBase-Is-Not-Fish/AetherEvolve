package com.zhiyong.HuJing.AetherEvolve.plugin.api;

import java.util.List;

/**
 * Routing facts handed to a ModelRouter before each model call. Only shape metadata is provided:
 * prompts, image data URLs, tool arguments and API keys are deliberately absent.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public record ModelRouteRequest(
        String callId,
        String requestedProviderId,
        String requestedModel,
        String feature,
        String caller,
        String taskId,
        String sessionId,
        boolean stream,
        boolean hasTools,
        int messageCount,
        int imageCount,
        int textChars,
        String complexity,
        ModelRouteCandidate defaultTarget,
        List<ModelRouteCandidate> candidates) {

    public ModelRouteRequest {
        if (requestedModel == null || requestedModel.isBlank()) {
            throw new IllegalArgumentException("route request requestedModel is required");
        }
        if (defaultTarget == null) {
            throw new IllegalArgumentException("route request defaultTarget is required");
        }
        callId = callId == null ? "" : callId.trim();
        requestedProviderId = blankToNull(requestedProviderId);
        requestedModel = requestedModel.trim();
        feature = feature == null || feature.isBlank() ? "model-chat" : feature.trim();
        caller = caller == null || caller.isBlank() ? "AetherEvolve" : caller.trim();
        taskId = blankToNull(taskId);
        sessionId = blankToNull(sessionId);
        messageCount = Math.max(0, messageCount);
        imageCount = Math.max(0, imageCount);
        textChars = Math.max(0, textChars);
        complexity = "complex".equalsIgnoreCase(complexity) ? "complex" : "simple";
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
