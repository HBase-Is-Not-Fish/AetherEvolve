package com.zhiyong.HuJing.AetherEvolve.dag;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.execution.ExecutionEventDraft;
import com.zhiyong.HuJing.AetherEvolve.execution.ExecutionEventPublisher;
import com.zhiyong.HuJing.AetherEvolve.execution.ExecutionTraceContext;
import com.zhiyong.HuJing.AetherEvolve.plugin.ToolInvocationService;
import com.zhiyong.HuJing.AetherEvolve.plugin.ToolRegistry;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolKind;
import tools.jackson.databind.ObjectMapper;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@Service
public class DagTaskService {
    private static final Logger log = LoggerFactory.getLogger(DagTaskService.class);
    private static final Pattern NODE_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$");
    private static final Set<String> TERMINAL = Set.of("succeeded", "failed", "canceled", "blocked");
    private static final int DEFAULT_SAFE_MAX_ATTEMPTS = 3;
    private static final long DEFAULT_RETRY_BACKOFF_MS = 500;
    private static final long DEFAULT_RETRY_BACKOFF_MAX_MS = 30_000;
    private final DagStateStore store;
    private final ToolInvocationService tools;
    private final ToolRegistry registry;
    private final ObjectMapper mapper;
    private final ExecutionEventPublisher executionEvents;
    private final ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("aether-dag-", 0).factory());
    private final Map<String, TaskHandle> handles = new ConcurrentHashMap<>();
    private volatile boolean stopping;

    public DagTaskService(DagStateStore store, ToolInvocationService tools, ToolRegistry registry, ObjectMapper mapper,
                          ExecutionEventPublisher executionEvents) {
        this.store = store;
        this.tools = tools;
        this.registry = registry;
        this.mapper = mapper;
        this.executionEvents = executionEvents;
    }

    public Map<String, Object> createTask(String goal, List<DagNodeSpec> nodes, Boolean autoStart, Integer maxParallelism) {
        if (goal == null || goal.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "goal 不能为空");
        }
        if (nodes == null || nodes.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "nodes 不能为空");
        }
        validateGraph(nodes);
        int parallelism = maxParallelism == null ? 4 : maxParallelism;
        if (parallelism < 1 || parallelism > 32) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "maxParallelism 必须在 1..32");
        }
        String taskId = "task-" + UUID.randomUUID();
        DagStateStore.TaskRow task = store.createTask(taskId, goal, nodes, parallelism);
        TaskHandle handle = new TaskHandle(task.taskId());
        handles.put(task.taskId(), handle);
        log.info("dag.task.created taskId={} nodes={} maxParallelism={}", task.taskId(), nodes.size(), parallelism);
        if (autoStart == null || autoStart) {
            startLoop(handle);
        }
        return view(task.taskId());
    }

    public Map<String, Object> startTask(String taskId) {
        TaskHandle handle = handle(taskId);
        synchronized (handle.lock) {
            DagStateStore.TaskRow task = requireTask(taskId);
            if (TERMINAL.contains(task.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "TASK_ALREADY_TERMINAL", "任务已终止: " + task.status());
            }
            if ("canceling".equals(task.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "TASK_CANCELING", "任务正在取消，不能再启动");
            }
            if (!"created".equals(task.status()) && handle.loopActive.get()) {
                return view(taskId);
            }
            startLoop(handle);
        }
        return view(taskId);
    }

    public Map<String, Object> cancelTask(String taskId, String reason) {
        TaskHandle handle = handle(taskId);
        synchronized (handle.lock) {
            DagStateStore.TaskRow task = requireTask(taskId);
            if (TERMINAL.contains(task.status())) {
                if ("canceled".equals(task.status())) {
                    return view(taskId);
                }
                throw new ApiException(HttpStatus.CONFLICT, "TASK_ALREADY_TERMINAL", "任务已终止，不能取消: " + task.status());
            }
            boolean firstRequest = !"canceling".equals(task.status());
            handle.cancelRequested = true;
            handle.cancelReason = reason;
            if (firstRequest) {
                store.requestCancel(taskId, reason);
            }
            interruptNodeThreads(handle);
            startLoop(handle);
            handle.lock.notifyAll();
        }
        log.info("dag.task.cancel_requested taskId={} reason={}", taskId, reason);
        return view(taskId);
    }

    public Map<String, Object> retryTask(String taskId, Boolean confirmUnsafe, String reason) {
        return retrySubgraph(taskId, null, true, confirmUnsafe, reason);
    }

    public Map<String, Object> retryNode(String taskId, String nodeId, Boolean confirmUnsafe, String reason) {
        return retrySubgraph(taskId, nodeId, false, confirmUnsafe, reason);
    }

    private Map<String, Object> retrySubgraph(String taskId, String nodeId, boolean wholeTask, Boolean confirmUnsafe, String reason) {
        TaskHandle handle = handle(taskId);
        synchronized (handle.lock) {
            DagStateStore.TaskRow task = requireTask(taskId);
            if (!TERMINAL.contains(task.status()) || "succeeded".equals(task.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "TASK_NOT_RETRYABLE",
                        "只有 failed/blocked/canceled 任务可人工重试，当前: " + task.status());
            }
            List<DagStateStore.NodeRow> rows = store.nodesForPlan(taskId, task.planId());
            Map<String, DagStateStore.NodeRow> byId = new LinkedHashMap<>();
            Map<String, List<String>> children = new LinkedHashMap<>();
            for (DagStateStore.NodeRow row : rows) {
                byId.put(row.spec().id(), row);
                children.put(row.spec().id(), new ArrayList<>());
            }
            for (DagStateStore.NodeRow row : rows) {
                for (String dependency : row.spec().dependsOn()) {
                    children.getOrDefault(dependency, List.of()).add(row.spec().id());
                }
            }
            Set<String> reset = new LinkedHashSet<>();
            if (wholeTask) {
                for (DagStateStore.NodeRow row : rows) {
                    if (!"succeeded".equals(row.state())) {
                        reset.add(row.spec().id());
                    }
                }
            } else {
                DagStateStore.NodeRow selected = nodeId == null ? null : byId.get(nodeId);
                if (selected == null) {
                    throw new ApiException(HttpStatus.NOT_FOUND, "NODE_NOT_FOUND", "节点不存在: " + nodeId);
                }
                if (!Set.of("failed", "unknown", "canceled").contains(selected.state())) {
                    throw new ApiException(HttpStatus.CONFLICT, "NODE_NOT_RETRYABLE",
                            "只有 failed/unknown/canceled 节点可人工重试，当前: " + selected.state());
                }
                for (String dependency : selected.spec().dependsOn()) {
                    DagStateStore.NodeRow upstream = byId.get(dependency);
                    if (upstream == null || !"succeeded".equals(upstream.state())) {
                        throw new ApiException(HttpStatus.CONFLICT, "NODE_DEPENDENCIES_NOT_SUCCEEDED",
                                "重试该节点前，其依赖必须已成功: " + dependency);
                    }
                }
                List<String> stack = new ArrayList<>();
                stack.add(selected.spec().id());
                while (!stack.isEmpty()) {
                    String current = stack.remove(stack.size() - 1);
                    if (!reset.add(current)) {
                        continue;
                    }
                    for (String child : children.getOrDefault(current, List.of())) {
                        if (!"succeeded".equals(byId.get(child).state())) {
                            stack.add(child);
                        }
                    }
                }
            }
            if (reset.isEmpty()) {
                throw new ApiException(HttpStatus.CONFLICT, "NOTHING_TO_RETRY", "没有可重试的未成功节点");
            }
            Map<String, Integer> attemptCounts = new LinkedHashMap<>();
            for (DagStateStore.AttemptRow attempt : store.attempts(taskId)) {
                attemptCounts.merge(attempt.nodeId(), 1, Integer::sum);
            }
            List<String> unsafe = new ArrayList<>();
            for (String id : reset) {
                DagStateStore.NodeRow row = byId.get(id);
                if (row == null) {
                    continue;
                }
                if ("running".equals(row.state())) {
                    throw new ApiException(HttpStatus.CONFLICT, "NODE_RUNNING", "节点仍在运行，不能重试: " + id);
                }
                boolean hadAttempt = attemptCounts.getOrDefault(id, 0) > 0;
                boolean sideEffectTool = "tool".equals(row.spec().kind()) && isSideEffect(row.spec().toolName());
                if ("unknown".equals(row.state()) || (hadAttempt && sideEffectTool)) {
                    unsafe.add(id);
                }
            }
            if (!unsafe.isEmpty() && !Boolean.TRUE.equals(confirmUnsafe)) {
                throw new ApiException(HttpStatus.CONFLICT, "RETRY_UNSAFE_CONFIRMATION_REQUIRED",
                        "以下节点有副作用或结果未知，重试可能重复执行，必须显式确认: " + String.join(", ", unsafe));
            }
            handle.cancelRequested = false;
            handle.cancelReason = null;
            store.resetNodesForRetry(taskId, new ArrayList<>(reset), unsafe, reason, "operator");
            startLoop(handle);
            handle.lock.notifyAll();
            log.info("dag.task.retry_requested taskId={} nodes={} unsafe={} confirmUnsafe={} reason={}",
                    taskId, reset, unsafe, confirmUnsafe, reason);
        }
        return view(taskId);
    }

    private void interruptNodeThreads(TaskHandle handle) {
        for (Thread thread : new ArrayList<>(handle.nodeThreads.values())) {
            if (thread != null) {
                thread.interrupt();
            }
        }
    }

    public Map<String, Object> revise(String taskId, String reason, List<DagNodeSpec> add, List<String> remove, List<DagNodeSpec> replace) {
        TaskHandle handle = handle(taskId);
        synchronized (handle.lock) {
            DagStateStore.TaskRow task = requireTask(taskId);
            if (!"created".equals(task.status()) && !"running".equals(task.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "TASK_NOT_REVISABLE", "只有created/running任务可改图，当前: " + task.status());
            }
            List<DagStateStore.NodeRow> rows = store.nodesForPlan(taskId, task.planId());
            Map<String, DagNodeSpec> specs = new LinkedHashMap<>();
            Map<String, String> states = new LinkedHashMap<>();
            for (DagStateStore.NodeRow row : rows) {
                specs.put(row.spec().id(), row.spec());
                states.put(row.spec().id(), row.state());
            }
            List<String> removed = remove == null ? List.of() : remove;
            for (String id : removed) {
                if (!specs.containsKey(id)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "要移除的节点不存在: " + id);
                }
                if (!"pending".equals(states.get(id))) {
                    throw new ApiException(HttpStatus.CONFLICT, "NODE_ALREADY_EXECUTED", "只能移除未执行节点: " + id + " 当前=" + states.get(id));
                }
            }
            List<DagNodeSpec> replacements = replace == null ? List.of() : replace;
            for (DagNodeSpec replacement : replacements) {
                if (replacement.id() == null || !specs.containsKey(replacement.id())) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "要替换的节点不存在");
                }
                if (!"pending".equals(states.get(replacement.id()))) {
                    throw new ApiException(HttpStatus.CONFLICT, "NODE_ALREADY_EXECUTED", "只能替换未执行节点: " + replacement.id() + " 当前=" + states.get(replacement.id()));
                }
                if (removed.contains(replacement.id())) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "同一节点不能既remove又replace: " + replacement.id());
                }
            }
            for (String id : removed) {
                specs.remove(id);
            }
            for (DagNodeSpec replacement : replacements) {
                specs.put(replacement.id(), replacement);
            }
            List<DagNodeSpec> additions = add == null ? List.of() : add;
            List<String> addedIds = new ArrayList<>();
            for (DagNodeSpec added : additions) {
                if (added.id() == null || added.id().isBlank()) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "新增节点id不能为空");
                }
                if (specs.containsKey(added.id()) || store.nodeIdEverUsed(taskId, added.id())) {
                    throw new ApiException(HttpStatus.CONFLICT, "DAG_NODE_ID_REUSED", "新增节点id已存在或曾被本任务使用: " + added.id());
                }
                specs.put(added.id(), added);
                addedIds.add(added.id());
            }
            if (additions.isEmpty() && removed.isEmpty() && replacements.isEmpty()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "revise必须包含add/remove/replace之一");
            }
            List<DagNodeSpec> newNodes = new ArrayList<>(specs.values());
            validateGraph(newNodes);
            String newPlanId = "plan-" + UUID.randomUUID();
            store.revisePlan(taskId, newPlanId, task.revision() + 1, reason == null ? "" : reason, newNodes, addedIds, removed);
            log.info("dag.plan.revised taskId={} oldRevision={} newRevision={} added={} removed={} replaced={} reason={}",
                    taskId, task.revision(), task.revision() + 1, addedIds, removed, replacements.stream().map(DagNodeSpec::id).toList(), reason);
            handle.lock.notifyAll();
        }
        return view(taskId);
    }

    public Map<String, Object> getTask(String taskId) {
        requireTask(taskId);
        return view(taskId);
    }

    public List<Map<String, Object>> listTasks() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (DagStateStore.TaskRow task : store.listTasks()) {
            result.add(summary(task));
        }
        return result;
    }

    public Map<String, Object> events(String taskId) {
        requireTask(taskId);
        List<Map<String, Object>> items = new ArrayList<>();
        for (DagStateStore.EventRow event : store.events(taskId)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("eventSeq", event.eventSeq());
            item.put("eventId", event.eventId());
            item.put("type", event.type());
            item.put("occurredAt", event.occurredAt());
            item.put("payload", readJson(event.payloadJson()));
            items.add(item);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("taskId", taskId);
        response.put("events", items);
        return response;
    }

    public Map<String, Object> checkpoints(String taskId, int limit) {
        requireTask(taskId);
        List<Map<String, Object>> items = new ArrayList<>();
        for (DagStateStore.CheckpointRow checkpoint : store.checkpoints(taskId, limit <= 0 ? 20 : limit)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("checkpointId", checkpoint.checkpointId());
            item.put("eventSeq", checkpoint.eventSeq());
            item.put("createdAt", checkpoint.createdAt());
            item.put("state", readJson(checkpoint.stateJson()));
            items.add(item);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("taskId", taskId);
        response.put("returned", items.size());
        response.put("limit", Math.max(1, Math.min(limit <= 0 ? 20 : limit, 200)));
        response.put("checkpoints", items);
        return response;
    }

    private DagStateStore.TaskRow requireTask(String taskId) {
        DagStateStore.TaskRow task = store.getTask(taskId);
        if (task == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TASK_NOT_FOUND", "任务不存在: " + taskId);
        }
        return task;
    }

    private TaskHandle handle(String taskId) {
        return handles.computeIfAbsent(taskId, id -> {
            if (store.getTask(id) == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "TASK_NOT_FOUND", "任务不存在: " + taskId);
            }
            return new TaskHandle(id);
        });
    }

    private Map<String, Object> summary(DagStateStore.TaskRow task) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("taskId", task.taskId());
        item.put("goal", task.goal());
        item.put("status", task.status());
        item.put("planId", task.planId());
        item.put("revision", task.revision());
        item.put("maxParallelism", task.maxParallelism());
        item.put("createdAt", task.createdAt());
        item.put("updatedAt", task.updatedAt());
        item.put("completedAt", task.completedAt());
        item.put("error", task.errorJson() == null ? null : readJson(task.errorJson()));
        return item;
    }

    private Map<String, Object> view(String taskId) {
        DagStateStore.TaskRow task = requireTask(taskId);
        Map<String, Object> response = summary(task);
        response.put("ok", true);
        List<DagStateStore.NodeRow> rows = store.nodesForPlan(taskId, task.planId());
        List<DagStateStore.AttemptRow> attemptRows = store.attempts(taskId);
        Map<String, Integer> nodeAttempts = new LinkedHashMap<>();
        Map<String, Long> nodeElapsed = new LinkedHashMap<>();
        for (DagStateStore.AttemptRow attempt : attemptRows) {
            nodeAttempts.merge(attempt.nodeId(), 1, Integer::sum);
            if (attempt.startedAt() != null && attempt.endedAt() != null) {
                try {
                    nodeElapsed.merge(attempt.nodeId(),
                            java.time.Duration.between(Instant.parse(attempt.startedAt()), Instant.parse(attempt.endedAt())).toMillis(),
                            Long::sum);
                } catch (Exception ignored) {
                    // Malformed historical timestamps are not turned into fake durations.
                }
            }
        }
        Map<String, String> states = new LinkedHashMap<>();
        for (DagStateStore.NodeRow row : rows) {
            states.put(row.spec().id(), row.state());
        }
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (DagStateStore.NodeRow row : rows) {
            DagNodeSpec spec = row.spec();
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", spec.id());
            node.put("title", spec.title());
            node.put("kind", spec.kind());
            node.put("dependsOn", spec.dependsOn());
            node.put("toolName", spec.toolName());
            node.put("arguments", spec.arguments());
            node.put("timeoutMs", spec.timeoutMs());
            node.put("durationMs", spec.durationMs());
            boolean safe = safeNode(spec);
            node.put("safeToRetry", safe);
            node.put("maxAttempts", maxAttempts(spec));
            node.put("retryBackoffMs", backoffBaseMs(spec));
            node.put("retryBackoffMaxMs", backoffMaxMs(spec));
            node.put("retryUnsafe", Boolean.TRUE.equals(spec.retryUnsafe()));
            node.put("nextAttemptAt", row.nextAttemptAt());
            node.put("lastError", row.errorJson() == null ? null : readJson(row.errorJson()));
            node.put("attemptCount", nodeAttempts.getOrDefault(spec.id(), 0));
            node.put("retryCount", Math.max(0, nodeAttempts.getOrDefault(spec.id(), 0) - 1));
            node.put("elapsedMs", nodeElapsed.get(spec.id()));
            String state = row.state();
            if ("pending".equals(state) && spec.dependsOn().stream().allMatch(id -> "succeeded".equals(states.get(id)))) {
                state = "ready";
            }
            node.put("status", state);
            node.put("attemptId", row.attemptId());
            node.put("result", row.resultJson() == null ? null : readJson(row.resultJson()));
            nodes.add(node);
        }
        response.put("nodes", nodes);
        List<Map<String, Object>> attempts = new ArrayList<>();
        for (DagStateStore.AttemptRow attempt : attemptRows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("attemptId", attempt.attemptId());
            item.put("nodeId", attempt.nodeId());
            item.put("planId", attempt.planId());
            item.put("attemptNo", attempt.attemptNo());
            item.put("status", attempt.status());
            item.put("startedAt", attempt.startedAt());
            item.put("endedAt", attempt.endedAt());
            Long durationMs = null;
            if (attempt.startedAt() != null && attempt.endedAt() != null) {
                try {
                    durationMs = java.time.Duration.between(Instant.parse(attempt.startedAt()), Instant.parse(attempt.endedAt())).toMillis();
                } catch (Exception ignored) {
                    durationMs = null;
                }
            }
            item.put("durationMs", durationMs);
            item.put("result", attempt.resultJson() == null ? null : readJson(attempt.resultJson()));
            item.put("error", attempt.errorJson() == null ? null : readJson(attempt.errorJson()));
            attempts.add(item);
        }
        response.put("attempts", attempts);
        long retryCount = nodeAttempts.values().stream().mapToLong(count -> Math.max(0, count - 1)).sum();
        response.put("retryCount", retryCount);
        response.put("metrics", Map.of(
                "attempts", attemptRows.size(),
                "retries", retryCount,
                "runningNodes", rows.stream().filter(row -> "running".equals(row.state())).count(),
                "retryWaitingNodes", rows.stream().filter(row -> "retry_wait".equals(row.state())).count()));
        return response;
    }

    private Object readJson(String json) {
        try {
            return mapper.readValue(json, Object.class);
        } catch (Exception exception) {
            return json;
        }
    }

    private void validateGraph(List<DagNodeSpec> nodes) {
        Map<String, DagNodeSpec> byId = new LinkedHashMap<>();
        for (DagNodeSpec node : nodes) {
            if (node == null || node.id() == null || !NODE_ID.matcher(node.id()).matches()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "节点id不合法");
            }
            if (byId.put(node.id(), node) != null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "节点id重复: " + node.id());
            }
            String kind = node.kind();
            if ("tool".equals(kind)) {
                if (node.toolName() == null || node.toolName().isBlank()) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "tool节点需要toolName: " + node.id());
                }
                if (node.timeoutMs() != null && (node.timeoutMs() <= 0 || node.timeoutMs() > 3600000)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "timeoutMs必须在1..3600000: " + node.id());
                }
            } else if ("delay".equals(kind)) {
                if (node.durationMs() == null || node.durationMs() < 0 || node.durationMs() > 3600000) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "delay节点需要0..3600000的durationMs: " + node.id());
                }
            } else {
                throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "未知节点kind: " + kind);
            }
            if (node.maxAttempts() != null && (node.maxAttempts() < 1 || node.maxAttempts() > 20)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "maxAttempts必须在1..20: " + node.id());
            }
            if (node.retryBackoffMs() != null && (node.retryBackoffMs() < 0 || node.retryBackoffMs() > 60000)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "retryBackoffMs必须在0..60000: " + node.id());
            }
            if (node.retryBackoffMaxMs() != null && (node.retryBackoffMaxMs() < 0 || node.retryBackoffMaxMs() > 600000)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "retryBackoffMaxMs必须在0..600000: " + node.id());
            }
        }
        for (DagNodeSpec node : nodes) {
            Set<String> seenDependencies = new HashSet<>();
            for (String dependency : node.dependsOn()) {
                if (!seenDependencies.add(dependency)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "节点依赖重复: " + node.id() + " -> " + dependency);
                }
                if (node.id().equals(dependency)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_CYCLE", "节点不能依赖自己: " + node.id());
                }
                if (!byId.containsKey(dependency)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_INVALID", "节点依赖不存在: " + node.id() + " -> " + dependency);
                }
            }
        }
        Set<String> visiting = new HashSet<>();
        Set<String> visited = new HashSet<>();
        for (String id : byId.keySet()) {
            if (!visited.contains(id) && hasCycle(id, byId, visiting, visited)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "DAG_CYCLE", "DAG存在环");
            }
        }
    }

    private boolean hasCycle(String id, Map<String, DagNodeSpec> byId, Set<String> visiting, Set<String> visited) {
        if (visiting.contains(id)) {
            return true;
        }
        if (!visited.add(id)) {
            return false;
        }
        visiting.add(id);
        for (String next : byId.get(id).dependsOn()) {
            if (hasCycle(next, byId, visiting, visited)) {
                return true;
            }
        }
        visiting.remove(id);
        return false;
    }

    private void startLoop(TaskHandle handle) {
        executor.submit(() -> runLoop(handle));
    }

    private void runLoop(TaskHandle handle) {
        if (!handle.loopActive.compareAndSet(false, true)) {
            return;
        }
        try {
            while (!stopping) {
                synchronized (handle.lock) {
                    DagStateStore.TaskRow task = store.getTask(handle.taskId);
                    if (task == null || TERMINAL.contains(task.status())) {
                        return;
                    }
                    if ("canceling".equals(task.status())) {
                        List<DagStateStore.NodeRow> cancelRows = store.nodesForPlan(handle.taskId, task.planId());
                        boolean queuedLeft = cancelRows.stream().anyMatch(row -> "pending".equals(row.state()) || "retry_wait".equals(row.state()));
                        if (queuedLeft) {
                            // A task recovered mid-cancel or a late manual reset must
                            // not leave unstarted nodes behind when the task ends.
                            store.requestCancel(handle.taskId, handle.cancelReason);
                            cancelRows = store.nodesForPlan(handle.taskId, task.planId());
                        }
                        boolean anyRunning = cancelRows.stream().anyMatch(row -> "running".equals(row.state()));
                        if (!anyRunning && handle.nodeThreads.isEmpty()) {
                            finishCanceled(handle, task, cancelRows);
                            return;
                        }
                        handle.lock.wait(500);
                        continue;
                    }
                    if ("created".equals(task.status())) {
                        store.markRunning(handle.taskId);
                    }
                    List<DagStateStore.NodeRow> rows = store.nodesForPlan(handle.taskId, task.planId());
                    Map<String, String> states = new LinkedHashMap<>();
                    for (DagStateStore.NodeRow row : rows) {
                        states.put(row.spec().id(), row.state() == null ? "pending" : row.state());
                    }
                    Map<String, Integer> attemptNumbers = new LinkedHashMap<>();
                    for (DagStateStore.AttemptRow attempt : store.attempts(handle.taskId)) {
                        attemptNumbers.merge(attempt.nodeId(), 1, Integer::sum);
                    }
                    long running = states.values().stream().filter("running"::equals).count();
                    int launched = 0;
                    long nowMs = System.currentTimeMillis();
                    long nextRetryMs = Long.MAX_VALUE;
                    for (DagStateStore.NodeRow row : rows) {
                        DagNodeSpec spec = row.spec();
                        if (running >= task.maxParallelism()) {
                            continue;
                        }
                        boolean dependenciesSucceeded = spec.dependsOn().stream().allMatch(id -> "succeeded".equals(states.get(id)));
                        if (!dependenciesSucceeded) {
                            continue;
                        }
                        String state = row.state() == null ? "pending" : row.state();
                        if (!"pending".equals(state) && !"retry_wait".equals(state)) {
                            continue;
                        }
                        if ("retry_wait".equals(state)) {
                            long dueMs = parseEpochMillis(row.nextAttemptAt());
                            if (dueMs > nowMs) {
                                nextRetryMs = Math.min(nextRetryMs, dueMs);
                                continue;
                            }
                        }
                        int attemptNo = attemptNumbers.getOrDefault(spec.id(), 0) + 1;
                        String attemptId = "att-" + UUID.randomUUID();
                        store.startAttempt(handle.taskId, task.planId(), spec, attemptId, attemptNo);
                        attemptNumbers.put(spec.id(), attemptNo);
                        states.put(spec.id(), "running");
                        running++;
                        launched++;
                        Thread nodeThread = Thread.ofVirtual().name("aether-dag-node-" + spec.id() + "-", 0)
                                .unstarted(() -> executeNode(handle, task.planId(), task.revision(), spec, attemptId, attemptNo));
                        handle.nodeThreads.put(attemptId, nodeThread);
                        nodeThread.start();
                    }
                    if (running == 0 && launched == 0) {
                        boolean retryWaiting = rows.stream().anyMatch(row -> "retry_wait".equals(row.state())
                                && row.spec().dependsOn().stream().allMatch(id -> "succeeded".equals(states.get(id))));
                        if (retryWaiting) {
                            long waitMs = nextRetryMs == Long.MAX_VALUE ? 1000
                                    : Math.max(25, Math.min(1000, nextRetryMs - System.currentTimeMillis()));
                            handle.lock.wait(waitMs);
                            continue;
                        }
                        boolean allSucceeded = !rows.isEmpty() && rows.stream().allMatch(row -> "succeeded".equals(row.state()));
                        if (allSucceeded) {
                            store.finishTask(handle.taskId, "succeeded", null);
                            log.info("dag.task.succeeded taskId={} revision={}", handle.taskId, task.revision());
                        } else {
                            boolean anyUnknown = rows.stream().anyMatch(row -> "unknown".equals(row.state()));
                            String status = anyUnknown ? "blocked" : "failed";
                            Map<String, Object> error = new LinkedHashMap<>();
                            error.put("code", anyUnknown ? "NODE_RESULT_UNKNOWN" : "NODE_FAILED");
                            error.put("message", anyUnknown ? "任务中有结果未知节点，等待重观察/重规划" : "任务有失败/取消或无法继续的节点");
                            error.put("nodes", rows.stream().filter(row -> !"succeeded".equals(row.state())).map(row -> Map.of("nodeId", row.spec().id(), "status", row.state())).toList());
                            store.finishTask(handle.taskId, status, mapper.writeValueAsString(error));
                            log.info("dag.task.{} taskId={} revision={}", status, handle.taskId, task.revision());
                        }
                        return;
                    }
                    long waitMs = running >= task.maxParallelism() || nextRetryMs == Long.MAX_VALUE
                            ? 1000 : Math.max(25, Math.min(1000, nextRetryMs - System.currentTimeMillis()));
                    handle.lock.wait(waitMs);
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } catch (Exception exception) {
            log.error("dag.loop.failed taskId={}", handle.taskId, exception);
        } finally {
            handle.loopActive.set(false);
            synchronized (handle.lock) {
                if (!stopping) {
                    DagStateStore.TaskRow task = store.getTask(handle.taskId);
                    if (task != null && !TERMINAL.contains(task.status())) {
                        try {
                            handle.lock.wait(100);
                        } catch (InterruptedException ignored) {
                        }
                    }
                }
            }
        }
    }

    private void finishCanceled(TaskHandle handle, DagStateStore.TaskRow task, List<DagStateStore.NodeRow> rows) throws Exception {
        List<Map<String, Object>> nodes = new ArrayList<>();
        List<String> unknownNodes = new ArrayList<>();
        for (DagStateStore.NodeRow row : rows) {
            if (!"succeeded".equals(row.state())) {
                nodes.add(Map.of("nodeId", row.spec().id(), "status", String.valueOf(row.state())));
            }
            if ("unknown".equals(row.state())) {
                unknownNodes.add(row.spec().id());
            }
        }
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", "TASK_CANCELED");
        error.put("message", "任务已按请求取消");
        error.put("reason", handle.cancelReason);
        error.put("nodes", nodes);
        error.put("unknownNodes", unknownNodes);
        store.finishTask(task.taskId(), "canceled", mapper.writeValueAsString(error));
        log.info("dag.task.canceled taskId={} revision={} unknownNodes={}", task.taskId(), task.revision(), unknownNodes);
    }

    private static long parseEpochMillis(String iso) {
        if (iso == null || iso.isBlank()) {
            return Long.MAX_VALUE;
        }
        try {
            return Instant.parse(iso).toEpochMilli();
        } catch (Exception exception) {
            return Long.MAX_VALUE;
        }
    }

    private void executeNode(TaskHandle handle, String planId, int planRevision, DagNodeSpec spec, String attemptId, int attemptNo) {
        String attemptStatus = "failed";
        String nodeStatus = "failed";
        String resultJson = null;
        String errorJson = null;
        String payloadJson = "{}";
        boolean skipFinish = false;
        Map<String, Object> startedPayload = new LinkedHashMap<>();
        startedPayload.put("nodeKind", spec.kind());
        if (spec.toolName() != null) {
            startedPayload.put("toolName", spec.toolName());
        }
        ExecutionEventPublisher.Published attemptStarted = executionEvents.publish(new ExecutionEventDraft(
                ExecutionEventDraft.id("dag-attempt", attemptId, "started"), "dag.attempt.started",
                System.currentTimeMillis(), "core.dag", "AetherEvolve", null, handle.taskId, planId, planRevision,
                spec.id(), attemptId, null, null, handle.taskId, null, "running", startedPayload, null));
        String attemptCausation = attemptStarted.failed() ? null : attemptStarted.eventId();
        String terminalCausation = attemptCausation;
        String toolCallIdForEvent = null;
        String toolStatusForEvent = null;
        String eventErrorCode = null;
        try {
            if ("delay".equals(spec.kind())) {
                long duration = spec.durationMs();
                Thread.sleep(duration);
                attemptStatus = "succeeded";
                nodeStatus = "succeeded";
                Map<String, Object> output = new LinkedHashMap<>();
                output.put("sleptMs", duration);
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("status", "succeeded");
                result.put("ok", true);
                result.put("output", output);
                resultJson = mapper.writeValueAsString(result);
                payloadJson = mapper.writeValueAsString(Map.of("nodeId", spec.id(), "attemptId", attemptId, "status", "succeeded"));
            } else {
                ExecutionTraceContext trace = new ExecutionTraceContext(null, handle.taskId, planId, planRevision,
                        spec.id(), attemptId, handle.taskId, attemptCausation);
                Map<String, Object> invocationResult = tools.invoke(spec.toolName(), spec.arguments(), spec.timeoutMs(),
                        "dag:" + handle.taskId + ":" + spec.id(), trace);
                resultJson = mapper.writeValueAsString(invocationResult);
                String status = String.valueOf(invocationResult.get("status"));
                Object toolCallIdValue = invocationResult.get("toolCallId");
                if (toolCallIdValue instanceof String text && !text.isBlank()) {
                    toolCallIdForEvent = text;
                }
                toolStatusForEvent = status;
                Object terminalEventId = invocationResult.get("executionEventId");
                if (terminalEventId instanceof String text && !text.isBlank()) {
                    terminalCausation = text;
                }
                Object toolError = invocationResult.get("error");
                if (toolError instanceof Map<?, ?> toolErrorMap && toolErrorMap.get("code") != null) {
                    eventErrorCode = String.valueOf(toolErrorMap.get("code"));
                }
                switch (status) {
                    case "succeeded" -> {
                        attemptStatus = "succeeded";
                        nodeStatus = "succeeded";
                    }
                    case "timedOut" -> {
                        attemptStatus = "timedOut";
                        ToolRegistry.Entry entry = registry.find(spec.toolName());
                        ToolKind kind = entry == null ? ToolKind.sideEffect : entry.provider().descriptor().kind();
                        nodeStatus = kind == ToolKind.read ? "failed" : "unknown";
                    }
                    case "canceled" -> {
                        attemptStatus = "canceled";
                        nodeStatus = "canceled";
                    }
                    case "unknown" -> {
                        attemptStatus = "unknown";
                        nodeStatus = "unknown";
                    }
                    default -> {
                        attemptStatus = "failed";
                        nodeStatus = "failed";
                    }
                }
                Object error = invocationResult.get("error");
                errorJson = error == null ? null : mapper.writeValueAsString(error);
                payloadJson = mapper.writeValueAsString(Map.of("nodeId", spec.id(), "attemptId", attemptId, "status", nodeStatus,
                        "toolCallId", String.valueOf(invocationResult.get("toolCallId")), "toolStatus", status));
            }
        } catch (InterruptedException exception) {
            if (stopping) {
                Thread.currentThread().interrupt();
                skipFinish = true;
                return;
            }
            Thread.currentThread().interrupt();
            attemptStatus = "canceled";
            nodeStatus = "canceled";
            eventErrorCode = "TOOL_CANCELED";
            errorJson = errorJson("TOOL_CANCELED", "node execution interrupted");
            payloadJson = mapper.writeValueAsString(Map.of("nodeId", spec.id(), "attemptId", attemptId, "status", nodeStatus));
        } catch (Throwable throwable) {
            if (stopping) {
                skipFinish = true;
                return;
            }
            log.warn("dag.node.failed taskId={} nodeId={} reason={}", handle.taskId, spec.id(), throwable.toString());
            eventErrorCode = "NODE_EXECUTION_FAILED";
            errorJson = errorJson("NODE_EXECUTION_FAILED", throwable.getClass().getSimpleName() + ": " + throwable.getMessage());
            payloadJson = mapper.writeValueAsString(Map.of("nodeId", spec.id(), "attemptId", attemptId, "status", nodeStatus));
        } finally {
            if (errorJson == null && "failed".equals(nodeStatus)) {
                errorJson = errorJson("NODE_EXECUTION_FAILED", "node failed without structured error");
            }
            boolean retryScheduled = false;
            String retryNextAt = null;
            long retryDelay = 0;
            if (!skipFinish) {
                synchronized (handle.lock) {
                    handle.nodeThreads.remove(attemptId);
                    if (!handle.cancelRequested && !"canceled".equals(nodeStatus) && !"succeeded".equals(nodeStatus)) {
                        boolean safe = safeNode(spec);
                        boolean retryUnsafe = Boolean.TRUE.equals(spec.retryUnsafe());
                        boolean statusRetryable = "failed".equals(nodeStatus) || "unknown".equals(nodeStatus);
                        int maxAttempts = maxAttempts(spec);
                        if ((safe || retryUnsafe) && statusRetryable && attemptNo < maxAttempts) {
                            retryDelay = retryDelayMs(spec, attemptNo);
                            retryNextAt = Instant.now().plusMillis(retryDelay).toString();
                            store.scheduleRetry(handle.taskId, spec.id(), attemptId, attemptStatus, resultJson, errorJson,
                                    retryNextAt, attemptNo, maxAttempts, retryDelay);
                            retryScheduled = true;
                        } else {
                            store.finishAttempt(handle.taskId, spec.id(), attemptId, attemptStatus, nodeStatus, resultJson, errorJson, payloadJson);
                        }
                    } else {
                        store.finishAttempt(handle.taskId, spec.id(), attemptId, attemptStatus, nodeStatus, resultJson, errorJson, payloadJson);
                    }
                    handle.lock.notifyAll();
                }
                Map<String, Object> completedPayload = new LinkedHashMap<>();
                completedPayload.put("attemptStatus", attemptStatus);
                completedPayload.put("nodeStatus", nodeStatus);
                if (toolStatusForEvent != null) {
                    completedPayload.put("toolStatus", toolStatusForEvent);
                }
                if (eventErrorCode != null) {
                    completedPayload.put("errorCode", eventErrorCode);
                }
                if (retryScheduled) {
                    completedPayload.put("retryScheduled", true);
                    completedPayload.put("retryAttemptNo", attemptNo + 1);
                    completedPayload.put("nextAttemptAt", retryNextAt);
                    completedPayload.put("retryDelayMs", retryDelay);
                }
                executionEvents.publish(new ExecutionEventDraft(
                        ExecutionEventDraft.id("dag-attempt", attemptId, "completed"), "dag.attempt.completed",
                        System.currentTimeMillis(), "core.dag", "AetherEvolve", null, handle.taskId, planId,
                        planRevision, spec.id(), attemptId, null, toolCallIdForEvent, handle.taskId, terminalCausation,
                        nodeStatus, completedPayload, null));
            } else {
                synchronized (handle.lock) {
                    handle.nodeThreads.remove(attemptId);
                    handle.lock.notifyAll();
                }
            }
        }
    }

    private String errorJson(String code, String message) {
        try {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", code);
            error.put("message", message);
            error.put("retryable", false);
            return mapper.writeValueAsString(error);
        } catch (Exception exception) {
            return "{\"code\":\"" + code + "\"}";
        }
    }

    public boolean safeToRetry(DagStateStore.NodeRow row) {
        return safeNode(row.spec());
    }

    private boolean safeNode(DagNodeSpec spec) {
        if ("delay".equals(spec.kind())) {
            return true;
        }
        if ("tool".equals(spec.kind())) {
            ToolKind kind = toolKind(spec.toolName());
            return kind == ToolKind.read || kind == ToolKind.ensure;
        }
        return false;
    }

    private ToolKind toolKind(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return null;
        }
        ToolRegistry.Entry entry = registry.find(toolName);
        return entry == null ? null : entry.provider().descriptor().kind();
    }

    private boolean isSideEffect(String toolName) {
        return toolKind(toolName) == ToolKind.sideEffect;
    }

    /** Null policy fields use the documented defaults; explicit values win. */
    private int maxAttempts(DagNodeSpec spec) {
        if (spec.maxAttempts() != null) {
            return spec.maxAttempts();
        }
        if (safeNode(spec)) {
            return DEFAULT_SAFE_MAX_ATTEMPTS;
        }
        return Boolean.TRUE.equals(spec.retryUnsafe()) ? 2 : 1;
    }

    private long backoffBaseMs(DagNodeSpec spec) {
        return spec.retryBackoffMs() == null ? DEFAULT_RETRY_BACKOFF_MS : spec.retryBackoffMs();
    }

    private long backoffMaxMs(DagNodeSpec spec) {
        return spec.retryBackoffMaxMs() == null ? DEFAULT_RETRY_BACKOFF_MAX_MS : spec.retryBackoffMaxMs();
    }

    private long retryDelayMs(DagNodeSpec spec, int attemptNo) {
        long base = backoffBaseMs(spec);
        long max = backoffMaxMs(spec);
        if (base <= 0 || max <= 0) {
            return 0;
        }
        int exponent = Math.min(20, Math.max(0, attemptNo - 1));
        long factor = 1L << exponent;
        if (base > max / factor) {
            return max;
        }
        return Math.min(max, base * factor);
    }

    private void verifyCheckpoint(DagStateStore.TaskRow task) {
        DagStateStore.CheckpointRow checkpoint = store.latestCheckpoint(task.taskId());
        if (checkpoint == null) {
            store.recordRecoveryEvent(task.taskId(), "task.checkpoint_missing", "{}");
            return;
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("checkpointId", checkpoint.checkpointId());
        detail.put("eventSeq", checkpoint.eventSeq());
        boolean valid = true;
        List<String> mismatched = new ArrayList<>();
        try {
            var root = mapper.readTree(checkpoint.stateJson());
            if (!task.taskId().equals(root.path("taskId").asText())
                    || !task.planId().equals(root.path("planId").asText())
                    || task.revision() != root.path("revision").asInt()) {
                valid = false;
            }
            Map<String, String> snapshot = new LinkedHashMap<>();
            for (var node : root.path("nodes")) {
                snapshot.put(node.path("nodeId").asText(), node.path("status").asText(null));
            }
            for (DagStateStore.NodeRow row : store.nodesForPlan(task.taskId(), task.planId())) {
                if (!java.util.Objects.equals(snapshot.get(row.spec().id()), row.state())) {
                    mismatched.add(row.spec().id());
                }
            }
            valid = valid && mismatched.isEmpty();
        } catch (Exception exception) {
            valid = false;
        }
        detail.put("valid", valid);
        detail.put("mismatchedNodes", mismatched);
        try {
            String payload = mapper.writeValueAsString(detail);
            if (valid) {
                store.recordRecoveryEvent(task.taskId(), "task.checkpoint_verified", payload);
            } else {
                store.recordRecoveryEvent(task.taskId(), "task.checkpoint_mismatch", payload);
                store.rebuildCheckpoint(task.taskId());
                log.warn("dag.recovery.checkpoint_mismatch taskId={} mismatchedNodes={}", task.taskId(), mismatched);
            }
        } catch (Exception exception) {
            log.warn("dag.recovery.checkpoint_verify_failed taskId={} reason={}", task.taskId(), exception.toString());
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnReady() {
        for (DagStateStore.TaskRow task : store.recoverableTasks()) {
            TaskHandle handle = handles.computeIfAbsent(task.taskId(), TaskHandle::new);
            synchronized (handle.lock) {
                List<String> repaired = store.repairMissingNodeStatesFromCheckpoint(task.taskId());
                if (!repaired.isEmpty()) {
                    log.warn("dag.recovery.repaired_from_checkpoint taskId={} nodes={}", task.taskId(), repaired);
                }
                verifyCheckpoint(task);
                List<String> interrupted = store.markInterruptedAttemptsUnknown(task.taskId());
                if (!interrupted.isEmpty()) {
                    List<DagStateStore.NodeRow> rows = store.nodesForPlan(task.taskId(), task.planId());
                    Map<String, Integer> attemptNumbers = new LinkedHashMap<>();
                    for (DagStateStore.AttemptRow attempt : store.attempts(task.taskId())) {
                        attemptNumbers.merge(attempt.nodeId(), 1, Integer::sum);
                    }
                    for (String nodeId : interrupted) {
                        rows.stream().filter(row -> row.spec().id().equals(nodeId)).findFirst().ifPresent(row -> {
                            boolean budgetLeft = attemptNumbers.getOrDefault(nodeId, 0) < maxAttempts(row.spec());
                            if (!"canceling".equals(task.status()) && safeToRetry(row) && budgetLeft) {
                                store.resetNodePendingAfterRecovery(task.taskId(), nodeId);
                            } else if (!"canceling".equals(task.status()) && safeToRetry(row)) {
                                log.warn("dag.recovery.retry_budget_exhausted taskId={} nodeId={} attempts={} maxAttempts={}",
                                        task.taskId(), nodeId, attemptNumbers.getOrDefault(nodeId, 0), maxAttempts(row.spec()));
                            }
                        });
                    }
                    log.info("dag.recovery.classified taskId={} interruptedNodes={} ", task.taskId(), interrupted);
                }
                startLoop(handle);
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        stopping = true;
        for (TaskHandle handle : handles.values()) {
            synchronized (handle.lock) {
                interruptNodeThreads(handle);
            }
        }
        executor.shutdownNow();
    }

    private static final class TaskHandle {
        private final String taskId;
        private final Object lock = new Object();
        private final AtomicBoolean loopActive = new AtomicBoolean(false);
        private final Map<String, Thread> nodeThreads = new LinkedHashMap<>();
        private volatile boolean cancelRequested;
        private volatile String cancelReason;

        private TaskHandle(String taskId) {
            this.taskId = taskId;
        }
    }
}
