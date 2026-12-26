package com.zhiyong.HuJing.AetherEvolve.plugin.api;

import java.util.ArrayList;
import java.util.List;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public record ToolResult(
        String toolCallId,
        ToolStatus status,
        boolean ok,
        Object output,
        long outputBytes,
        boolean truncated,
        ToolError error,
        String logRef,
        List<String> artifacts,
        List<UsageReport> usage) {

    public ToolResult {
        artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
        usage = usage == null ? List.of() : new ArrayList<>(usage);
    }

    public static ToolResult succeeded(Object output) {
        return new ToolResult(null, ToolStatus.succeeded, true, output, 0, false, null, null, List.of(), List.of());
    }

    public static ToolResult failed(String code, String message, boolean retryable) {
        return new ToolResult(null, ToolStatus.failed, false, null, 0, false, new ToolError(code, message, retryable), null, List.of(), List.of());
    }

    public static ToolResult timedOut(String message) {
        return new ToolResult(null, ToolStatus.timedOut, false, null, 0, false, new ToolError("TOOL_TIMEOUT", message, true), null, List.of(), List.of());
    }

    public static ToolResult canceled() {
        return new ToolResult(null, ToolStatus.canceled, false, null, 0, false, new ToolError("TOOL_CANCELED", "tool call canceled", true), null, List.of(), List.of());
    }

    public static ToolResult unknown(String message) {
        return new ToolResult(null, ToolStatus.unknown, false, null, 0, false, new ToolError("TOOL_RESULT_UNKNOWN", message, false), null, List.of(), List.of());
    }
}
