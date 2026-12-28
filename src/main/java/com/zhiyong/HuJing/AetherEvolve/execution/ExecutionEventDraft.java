package com.zhiyong.HuJing.AetherEvolve.execution;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Append request for the versioned execution-event envelope (schema version 1).
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record ExecutionEventDraft(
        String eventId,
        String type,
        long occurredAtMs,
        String source,
        String actor,
        String sessionId,
        String taskId,
        String planId,
        Integer planRevision,
        String nodeId,
        String attemptId,
        String callId,
        String toolCallId,
        String correlationId,
        String causationId,
        String status,
        Map<String, Object> payload,
        String payloadRef) {
    public static final int SCHEMA_VERSION = 1;

    public ExecutionEventDraft {
        eventId = required(eventId, "eventId");
        type = required(type, "type");
        source = required(source, "source");
        if (occurredAtMs <= 0) {
            throw new IllegalArgumentException("occurredAtMs is required");
        }
        if (eventId.length() > 220) {
            throw new IllegalArgumentException("eventId is too long");
        }
        actor = clean(actor);
        sessionId = clean(sessionId);
        taskId = clean(taskId);
        planId = clean(planId);
        nodeId = clean(nodeId);
        attemptId = clean(attemptId);
        callId = clean(callId);
        toolCallId = clean(toolCallId);
        correlationId = clean(correlationId);
        causationId = clean(causationId);
        status = clean(status);
        payload = payload == null ? Map.of() : new LinkedHashMap<>(payload);
        payloadRef = clean(payloadRef);
    }

    /**
     * Stable deterministic id for a fact emitted by the core runtime. Replaying the same operation/phase is idempotent.
     */
    public static String id(String namespace, String reference, String phase) {
        return "aevt:" + required(namespace, "namespace") + ":" + required(reference, "reference") + ":" + required(phase, "phase");
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.trim();
    }

    private static String clean(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
