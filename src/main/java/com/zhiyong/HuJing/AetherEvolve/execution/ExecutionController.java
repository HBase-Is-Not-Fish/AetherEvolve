package com.zhiyong.HuJing.AetherEvolve.execution;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only execution observability API. It never mutates facts or projections.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@RestController
@RequestMapping("/api/v1/execution")
public class ExecutionController {
    private final ExecutionProjectionService projection;

    public ExecutionController(ExecutionProjectionService projection) {
        this.projection = projection;
    }

    @GetMapping("/events")
    public Map<String, Object> events(
            @RequestParam(value = "taskId", required = false) String taskId,
            @RequestParam(value = "sessionId", required = false) String sessionId,
            @RequestParam(value = "callId", required = false) String callId,
            @RequestParam(value = "toolCallId", required = false) String toolCallId,
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "order", required = false, defaultValue = "asc") String order) {
        return projection.events(taskId, sessionId, callId, toolCallId, type, cursor, limit, order);
    }

    @GetMapping("/timeline")
    public Map<String, Object> timeline(
            @RequestParam(value = "taskId", required = false) String taskId,
            @RequestParam(value = "sessionId", required = false) String sessionId) {
        return projection.timeline(taskId, sessionId);
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return projection.health();
    }
}
