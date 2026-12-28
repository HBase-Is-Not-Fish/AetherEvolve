package com.zhiyong.HuJing.AetherEvolve.execution;

import java.time.Instant;
import java.util.Map;

/**
 * Persisted execution-event envelope v1. localSeq is local ingestion order, not a cross-node total order.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record ExecutionEvent(
        int schemaVersion,
        String eventId,
        long localSeq,
        String type,
        long occurredAtMs,
        long recordedAtMs,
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
        String payloadRef,
        String payloadSha256,
        Long payloadBytes) {

    public ExecutionEvent {
        payload = payload == null ? Map.of() : payload;
    }

    public String occurredAt() {
        return Instant.ofEpochMilli(occurredAtMs).toString();
    }

    public String recordedAt() {
        return Instant.ofEpochMilli(recordedAtMs).toString();
    }
}
