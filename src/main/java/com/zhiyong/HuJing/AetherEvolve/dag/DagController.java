package com.zhiyong.HuJing.AetherEvolve.dag;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@RestController
@RequestMapping("/api/v1/tasks")
public class DagController {
    private final DagTaskService tasks;

    public DagController(DagTaskService tasks) {
        this.tasks = tasks;
    }

    public record CreateTaskRequest(String goal, List<DagNodeSpec> nodes, Boolean autoStart, Integer maxParallelism) {
    }

    public record RevisePlanRequest(String reason, List<DagNodeSpec> add, List<String> remove, List<DagNodeSpec> replace) {
    }

    public record CancelTaskRequest(String reason) {
    }

    public record RetryRequest(Boolean confirmUnsafe, String reason) {
    }

    @PostMapping
    public Map<String, Object> create(@RequestBody CreateTaskRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request is required");
        }
        return tasks.createTask(request.goal(), request.nodes(), request.autoStart(), request.maxParallelism());
    }

    @GetMapping
    public Map<String, Object> list() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("tasks", tasks.listTasks());
        return response;
    }

    @GetMapping("/{taskId}")
    public Map<String, Object> get(@PathVariable String taskId) {
        return tasks.getTask(taskId);
    }

    @PostMapping("/{taskId}/start")
    public Map<String, Object> start(@PathVariable String taskId) {
        return tasks.startTask(taskId);
    }

    @PostMapping("/{taskId}/cancel")
    public Map<String, Object> cancel(@PathVariable String taskId, @RequestBody(required = false) CancelTaskRequest request) {
        return tasks.cancelTask(taskId, request == null ? null : request.reason());
    }

    @PostMapping("/{taskId}/retry")
    public Map<String, Object> retry(@PathVariable String taskId, @RequestBody(required = false) RetryRequest request) {
        return tasks.retryTask(taskId, request == null ? null : request.confirmUnsafe(), request == null ? null : request.reason());
    }

    @PostMapping("/{taskId}/nodes/{nodeId}/retry")
    public Map<String, Object> retryNode(@PathVariable String taskId, @PathVariable String nodeId,
                                         @RequestBody(required = false) RetryRequest request) {
        return tasks.retryNode(taskId, nodeId, request == null ? null : request.confirmUnsafe(), request == null ? null : request.reason());
    }

    @GetMapping("/{taskId}/checkpoints")
    public Map<String, Object> checkpoints(@PathVariable String taskId,
                                           @org.springframework.web.bind.annotation.RequestParam(defaultValue = "20") int limit) {
        return tasks.checkpoints(taskId, limit);
    }

    @PostMapping("/{taskId}/plan/revise")
    public Map<String, Object> revise(@PathVariable String taskId, @RequestBody RevisePlanRequest request) {
        if (request == null) {
            request = new RevisePlanRequest("", null, null, null);
        }
        return tasks.revise(taskId, request.reason(), request.add(), request.remove(), request.replace());
    }

    @GetMapping("/{taskId}/events")
    public Map<String, Object> events(@PathVariable String taskId) {
        return tasks.events(taskId);
    }
}
