package com.zhiyong.HuJing.AetherEvolve.plugin;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@RestController
@RequestMapping("/api/v1")
public class ToolController {
    private final ToolInvocationService invocations;

    public ToolController(ToolInvocationService invocations) {
        this.invocations = invocations;
    }

    public record InvokeRequest(Map<String, Object> arguments, Long timeoutMs) {
    }

    @GetMapping("/tools")
    public Map<String, Object> tools() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("tools", invocations.listTools());
        return response;
    }

    @PostMapping("/tools/{name}/invoke")
    public Map<String, Object> invoke(@PathVariable String name,
                                     @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                     @RequestBody(required = false) InvokeRequest request) throws Exception {
        return invocations.invoke(name, request == null ? new LinkedHashMap<>() : request.arguments(),
                request == null ? null : request.timeoutMs(), idempotencyKey);
    }

    @GetMapping("/tool-calls/{toolCallId}")
    public Map<String, Object> toolCall(@PathVariable String toolCallId) throws Exception {
        return invocations.getCall(toolCallId);
    }

    @GetMapping("/tool-calls")
    public Map<String, Object> toolCalls(
            @RequestParam(value = "limit", required = false, defaultValue = "50") int limit,
            @RequestParam(value = "taskId", required = false) String taskId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "toolName", required = false) String toolName) throws Exception {
        return invocations.listCalls(limit, taskId, status, toolName);
    }
}
