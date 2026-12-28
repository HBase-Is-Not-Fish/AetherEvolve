package com.zhiyong.HuJing.AetherEvolve.execution;

/**
 * Optional host-side execution correlation handed from a caller (for example a DAG Attempt) to a tool or model service.
 * All fields are facts supplied by the caller; missing values remain null and are reported as unlinked.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record ExecutionTraceContext(
        String sessionId,
        String taskId,
        String planId,
        Integer planRevision,
        String nodeId,
        String attemptId,
        String correlationId,
        String causationId) {

    public ExecutionTraceContext {
        sessionId = clean(sessionId);
        taskId = clean(taskId);
        planId = clean(planId);
        nodeId = clean(nodeId);
        attemptId = clean(attemptId);
        correlationId = clean(correlationId);
        causationId = clean(causationId);
    }

    public static ExecutionTraceContext empty() {
        return new ExecutionTraceContext(null, null, null, null, null, null, null, null);
    }

    private static String clean(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
