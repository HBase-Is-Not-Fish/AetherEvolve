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
