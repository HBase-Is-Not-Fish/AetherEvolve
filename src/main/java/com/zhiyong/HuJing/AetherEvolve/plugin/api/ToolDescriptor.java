package com.zhiyong.HuJing.AetherEvolve.plugin.api;

import java.util.Map;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public record ToolDescriptor(
        String name,
        String description,
        Map<String, Object> inputSchema,
        ToolKind kind,
        long timeoutDefaultMs,
        long timeoutMaxMs,
        boolean idempotent) {

    public ToolDescriptor {
        if (name == null || name.isBlank() || description == null || kind == null || timeoutDefaultMs <= 0 || timeoutMaxMs < timeoutDefaultMs) {
            throw new IllegalArgumentException("invalid tool descriptor");
        }
        inputSchema = inputSchema == null ? Map.of("type", "object") : inputSchema;
    }
}
