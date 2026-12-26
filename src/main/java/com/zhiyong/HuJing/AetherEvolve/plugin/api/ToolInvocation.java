package com.zhiyong.HuJing.AetherEvolve.plugin.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public record ToolInvocation(
        String toolCallId,
        String toolName,
        Map<String, Object> arguments,
        String taskId,
        String attemptId,
        String idempotencyKey) {

    public ToolInvocation {
        arguments = arguments == null ? new LinkedHashMap<>() : new LinkedHashMap<>(arguments);
    }
}
