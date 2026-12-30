package com.zhiyong.HuJing.AetherEvolve.execution;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.CoreVersion;

/**
 * Read-only projection over execution events. Timeline operations are rebuilt on every call, never used as a source of truth.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Service
public class ExecutionProjectionService {
    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 200;
    private static final int TIMELINE_EVENT_CAP = 5000;
    private static final List<String> LINK_FIELDS = List.of(
            "sessionId", "taskId", "planId", "planRevision", "nodeId", "attemptId",
            "callId", "toolCallId", "correlationId", "causationId");
    private static final List<String> EVENT_TYPES = List.of(
            "dag.attempt.started", "dag.attempt.completed",
            "tool.call.started", "tool.call.completed",
            "model.call.started", "model.call.completed");
    private static final List<String> KNOWN_GAPS = List.of(
            "0.0.5.0 之前的 token/model/tool/DAG 历史尚未回填到 execution_events；只读适配器留待后续",
            "DAG 任务当前没有 sessionId 事实，DAG 事件中 sessionId 为空并标记 unlinked",
            "provider 解析前的模型失败不产生 model.call.* 事件；仍只在既有模型调用 JSON 中留痕",
            "0.0.8.0 提供基于持久化消息的上下文浏览，但不是 Prompt Manifest/逐轮完整 prompt 快照/逐消息 token 采集；Worker/租约、完整 DAG 运营台、集群与审计导出属于 O1–O5，本版未实现"
    );
    private final ExecutionEventStore store;
    private final ExecutionIngestHealthStore healthStore;

    public ExecutionProjectionService(ExecutionEventStore store, ExecutionIngestHealthStore healthStore) {
        this.store = store;
        this.healthStore = healthStore;
    }

    public Map<String, Object> events(String taskId, String sessionId, String callId, String toolCallId,
                                      String type, String cursor, Integer limit) {
        return events(taskId, sessionId, callId, toolCallId, type, cursor, limit, "asc");
    }

    public Map<String, Object> events(String taskId, String sessionId, String callId, String toolCallId,
                                      String type, String cursor, Integer limit, String order) {
        String cleanTask = clean(taskId);
        String cleanSession = clean(sessionId);
        String cleanCall = clean(callId);
        String cleanToolCall = clean(toolCallId);
        String cleanType = clean(type);
        String trimmedOrder = order == null ? "" : order.trim();
        boolean descending;
        String resolvedOrder;
        if (trimmedOrder.isEmpty() || "asc".equalsIgnoreCase(trimmedOrder)) {
            descending = false;
            resolvedOrder = "asc";
        } else if ("desc".equalsIgnoreCase(trimmedOrder)) {
            descending = true;
            resolvedOrder = "desc";
        } else {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EXECUTION_ORDER_INVALID", "order 必须为 asc 或 desc");
        }
        int pageLimit = validateLimit(limit);
        long boundary = descending && (cursor == null || cursor.isBlank()) ? Long.MAX_VALUE : parseCursor(cursor);
        List<ExecutionEvent> rows = store.query(cleanTask, cleanSession, cleanCall, cleanToolCall, cleanType,
                boundary, pageLimit + 1, descending);
        boolean hasMore = rows.size() > pageLimit;
        if (hasMore) {
            rows = rows.subList(0, pageLimit);
        }
        List<Map<String, Object>> views = new ArrayList<>();
        int unlinkedEvents = 0;
        int unknownEvents = 0;
        for (ExecutionEvent event : rows) {
            Map<String, Object> view = eventView(event);
            views.add(view);
            if (!((List<?>) view.get("unlinkedFields")).isEmpty()) {
                unlinkedEvents++;
            }
            if ("unknown".equals(event.status())) {
                unknownEvents++;
            }
        }
        String nextCursor = null;
        if (hasMore && !rows.isEmpty()) {
            nextCursor = String.valueOf(rows.get(rows.size() - 1).localSeq());
        }
        Map<String, Object> filters = new LinkedHashMap<>();
        putIfPresent(filters, "taskId", cleanTask);
        putIfPresent(filters, "sessionId", cleanSession);
        putIfPresent(filters, "callId", cleanCall);
        putIfPresent(filters, "toolCallId", cleanToolCall);
        putIfPresent(filters, "type", cleanType);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("contract", contract());
        result.put("filters", filters);
        result.put("count", views.size());
        result.put("hasMore", hasMore);
        result.put("nextCursor", nextCursor);
        result.put("order", resolvedOrder);
        result.put("unlinkedEvents", unlinkedEvents);
        result.put("unknownEvents", unknownEvents);
        result.put("events", views);
        return result;
    }

    public Map<String, Object> timeline(String taskId, String sessionId) {
        String cleanTask = clean(taskId);
        String cleanSession = clean(sessionId);
        List<ExecutionEvent> loaded = store.query(cleanTask, cleanSession, null, null, null, 0, TIMELINE_EVENT_CAP + 1);
        boolean truncated = loaded.size() > TIMELINE_EVENT_CAP;
        List<ExecutionEvent> rows = truncated ? new ArrayList<>(loaded.subList(0, TIMELINE_EVENT_CAP)) : loaded;
        Map<String, List<ExecutionEvent>> grouped = new LinkedHashMap<>();
        for (ExecutionEvent event : rows) {
            grouped.computeIfAbsent(groupKey(event), ignored -> new ArrayList<>()).add(event);
        }
        List<Map<String, Object>> operations = new ArrayList<>();
        int unknownOperations = 0;
        int operationsWithUnlinkedFields = 0;
        for (Map.Entry<String, List<ExecutionEvent>> entry : grouped.entrySet()) {
            Map<String, Object> operation = operation(entry.getKey(), entry.getValue());
            operations.add(operation);
            if (Boolean.TRUE.equals(operation.get("unknown"))) {
                unknownOperations++;
            }
            operationsWithUnlinkedFields += ((List<?>) operation.get("unlinkedFields")).isEmpty() ? 0 : 1;
        }
        Map<String, Object> filters = new LinkedHashMap<>();
        putIfPresent(filters, "taskId", cleanTask);
        putIfPresent(filters, "sessionId", cleanSession);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("contract", contract());
        result.put("filters", filters);
        result.put("groupCount", operations.size());
        result.put("unknownOperations", unknownOperations);
        result.put("operationsWithUnlinkedFields", operationsWithUnlinkedFields);
        result.put("truncated", truncated);
        result.put("operations", operations);
        return result;
    }

    public Map<String, Object> health() {
        ExecutionEventStore.Stats stats = store.stats();
        Map<String, Object> eventStore = new LinkedHashMap<>();
        eventStore.put("state", "ready");
        eventStore.put("eventCount", stats.eventCount());
        eventStore.put("latestLocalSeq", stats.latestLocalSeq());
        eventStore.put("schemaVersions", stats.schemaVersions());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("version", CoreVersion.VERSION);
        result.put("contract", contract());
        result.put("eventStore", eventStore);
        result.put("ingest", healthStore.snapshot());
        result.put("knownGaps", KNOWN_GAPS);
        return result;
    }

    private Map<String, Object> operation(String key, List<ExecutionEvent> events) {
        boolean hasAttempt = events.stream().anyMatch(event -> event.type().startsWith("dag.attempt."));
        boolean hasTool = events.stream().anyMatch(event -> event.type().startsWith("tool.call."));
        boolean hasModel = events.stream().anyMatch(event -> event.type().startsWith("model.call."));
        String kind = hasAttempt ? "dag_attempt" : hasTool ? "tool_call" : hasModel ? "model_call" : "unlinked";
        String startType;
        String terminalType;
        if ("dag_attempt".equals(kind)) {
            startType = "dag.attempt.started";
            terminalType = "dag.attempt.completed";
        } else if ("tool_call".equals(kind)) {
            startType = "tool.call.started";
            terminalType = "tool.call.completed";
        } else if ("model_call".equals(kind)) {
            startType = "model.call.started";
            terminalType = "model.call.completed";
        } else {
            startType = null;
            terminalType = null;
        }
        ExecutionEvent start = startType == null ? null : events.stream().filter(event -> startType.equals(event.type())).findFirst().orElse(null);
        ExecutionEvent terminal = null;
        if (terminalType != null) {
            for (ExecutionEvent event : events) {
                if (terminalType.equals(event.type())) {
                    terminal = event;
                }
            }
        }
        String status;
        String reason = null;
        boolean unknown = false;
        boolean startMissing;
        if (startType == null) {
            status = events.get(events.size() - 1).status() == null ? "unknown" : events.get(events.size() - 1).status();
            startMissing = false;
            reason = "unlinked_operation";
        } else if (terminal != null) {
            status = terminal.status() == null ? "unknown" : terminal.status();
            startMissing = start == null;
        } else {
            status = "unknown";
            unknown = true;
            startMissing = start == null;
            reason = "terminal_missing";
        }
        if ("unknown".equals(status) && reason == null) {
            reason = "status_unknown";
            unknown = true;
        }
        List<Map<String, Object>> views = new ArrayList<>();
        Set<String> unlinked = new LinkedHashSet<>();
        for (ExecutionEvent event : events) {
            Map<String, Object> view = eventView(event);
            views.add(view);
            for (Object field : (List<?>) view.get("unlinkedFields")) {
                unlinked.add(String.valueOf(field));
            }
        }
        Map<String, Object> operation = new LinkedHashMap<>();
        operation.put("kind", kind);
        operation.put("key", key);
        operation.put("status", status);
        operation.put("reason", reason);
        operation.put("unknown", unknown);
        operation.put("started", start != null);
        operation.put("terminal", terminal != null);
        operation.put("startMissing", startMissing);
        operation.put("taskId", first(events, ExecutionEvent::taskId));
        operation.put("sessionId", first(events, ExecutionEvent::sessionId));
        operation.put("planId", first(events, ExecutionEvent::planId));
        operation.put("planRevision", firstPlanRevision(events));
        operation.put("nodeId", first(events, ExecutionEvent::nodeId));
        operation.put("attemptId", first(events, ExecutionEvent::attemptId));
        operation.put("callIds", distinct(events, ExecutionEvent::callId));
        operation.put("toolCallIds", distinct(events, ExecutionEvent::toolCallId));
        operation.put("firstOccurredAtMs", events.get(0).occurredAtMs());
        operation.put("lastOccurredAtMs", events.get(events.size() - 1).occurredAtMs());
        if (start != null && terminal != null) {
            operation.put("durationMs", Math.max(0L, terminal.occurredAtMs() - start.occurredAtMs()));
        }
        operation.put("eventIds", events.stream().map(ExecutionEvent::eventId).toList());
        operation.put("unlinkedFields", List.copyOf(unlinked));
        operation.put("events", views);
        return operation;
    }

    private Map<String, Object> eventView(ExecutionEvent event) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("schemaVersion", event.schemaVersion());
        view.put("eventId", event.eventId());
        view.put("localSeq", event.localSeq());
        view.put("type", event.type());
        view.put("occurredAt", event.occurredAt());
        view.put("occurredAtMs", event.occurredAtMs());
        view.put("recordedAt", event.recordedAt());
        view.put("recordedAtMs", event.recordedAtMs());
        view.put("source", event.source());
        view.put("actor", event.actor());
        view.put("sessionId", event.sessionId());
        view.put("taskId", event.taskId());
        view.put("planId", event.planId());
        view.put("planRevision", event.planRevision());
        view.put("nodeId", event.nodeId());
        view.put("attemptId", event.attemptId());
        view.put("callId", event.callId());
        view.put("toolCallId", event.toolCallId());
        view.put("correlationId", event.correlationId());
        view.put("causationId", event.causationId());
        view.put("status", event.status());
        view.put("payload", event.payload());
        view.put("payloadRef", event.payloadRef());
        view.put("payloadSha256", event.payloadSha256());
        view.put("payloadBytes", event.payloadBytes());
        Map<String, String> linkage = new LinkedHashMap<>();
        List<String> unlinked = new ArrayList<>();
        addLink(linkage, unlinked, "sessionId", event.sessionId());
        addLink(linkage, unlinked, "taskId", event.taskId());
        addLink(linkage, unlinked, "planId", event.planId());
        addLink(linkage, unlinked, "planRevision", event.planRevision());
        addLink(linkage, unlinked, "nodeId", event.nodeId());
        addLink(linkage, unlinked, "attemptId", event.attemptId());
        addLink(linkage, unlinked, "callId", event.callId());
        addLink(linkage, unlinked, "toolCallId", event.toolCallId());
        addLink(linkage, unlinked, "correlationId", event.correlationId());
        addLink(linkage, unlinked, "causationId", event.causationId());
        view.put("linkage", linkage);
        view.put("unlinkedFields", List.copyOf(unlinked));
        return view;
    }

    private static void addLink(Map<String, String> linkage, List<String> unlinked, String field, Object value) {
        boolean linked = value != null && (!(value instanceof String text) || !text.isBlank());
        linkage.put(field, linked ? "linked" : "unlinked");
        if (!linked) {
            unlinked.add(field);
        }
    }

    private Map<String, Object> contract() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", ExecutionEventDraft.SCHEMA_VERSION);
        result.put("eventTypes", EVENT_TYPES);
        result.put("linkageFields", LINK_FIELDS);
        result.put("ordering", "GET /events is ordered by localSeq ASC (local ingestion order); not a cross-node total order");
        result.put("pagination", "cursor is the last returned localSeq; pass it as cursor= for the next page");
        result.put("unknownRule", "a started operation without a terminal event is reported as unknown/terminal_missing");
        result.put("missingRule", "missing ids remain null; linkage reports linked/unlinked and unlinkedFields lists every missing id");
        result.put("payloadPolicy", "metadata and references only; prompt text, tool arguments/output, credentials and apiKey are not copied into events");
        return result;
    }

    private static String groupKey(ExecutionEvent event) {
        if (event.attemptId() != null) {
            return "attempt:" + event.attemptId();
        }
        if (event.toolCallId() != null) {
            return "tool:" + event.toolCallId();
        }
        if (event.callId() != null) {
            return "call:" + event.callId();
        }
        return "unlinked:" + event.localSeq();
    }

    private static String first(List<ExecutionEvent> events, Field field) {
        for (ExecutionEvent event : events) {
            String value = field.value(event);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static Integer firstPlanRevision(List<ExecutionEvent> events) {
        for (ExecutionEvent event : events) {
            if (event.planRevision() != null) {
                return event.planRevision();
            }
        }
        return null;
    }

    private static List<String> distinct(List<ExecutionEvent> events, Field field) {
        Set<String> result = new LinkedHashSet<>();
        for (ExecutionEvent event : events) {
            String value = field.value(event);
            if (value != null) {
                result.add(value);
            }
        }
        return List.copyOf(result);
    }

    private static int validateLimit(Integer requested) {
        int limit = requested == null ? DEFAULT_LIMIT : requested;
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EXECUTION_LIMIT_INVALID", "limit 必须在 1.." + MAX_LIMIT + " 之间");
        }
        return limit;
    }

    private static long parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0L;
        }
        try {
            long value = Long.parseLong(cursor.trim());
            if (value < 0) {
                throw new NumberFormatException("negative");
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EXECUTION_CURSOR_INVALID", "cursor 必须是非负 localSeq");
        }
    }

    private static String clean(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static void putIfPresent(Map<String, Object> target, String key, String value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    @FunctionalInterface
    private interface Field {
        String value(ExecutionEvent event);
    }
}
