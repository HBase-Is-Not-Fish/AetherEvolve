package com.zhiyong.HuJing.AetherEvolve.plugin;

import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import tools.jackson.databind.ObjectMapper;
import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import com.zhiyong.HuJing.AetherEvolve.execution.ExecutionEventDraft;
import com.zhiyong.HuJing.AetherEvolve.execution.ExecutionEventPublisher;
import com.zhiyong.HuJing.AetherEvolve.execution.ExecutionTraceContext;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolError;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolInvocation;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolKind;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolResult;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolStatus;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@Service
public class ToolInvocationService {
    private static final Logger log = LoggerFactory.getLogger(ToolInvocationService.class);
    private static final int PREVIEW_BYTES = 65536;
    private final ToolRegistry registry;
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;
    private final ExecutionEventPublisher executionEvents;
    private final ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("aether-tool-call-", 0).factory());
    private final Map<String, ActiveCall> activeCalls = new ConcurrentHashMap<>();

    public ToolInvocationService(ToolRegistry registry, WorkRoot workRoot, ObjectMapper mapper,
                                 ExecutionEventPublisher executionEvents) {
        this.registry = registry;
        this.workRoot = workRoot;
        this.mapper = mapper;
        this.executionEvents = executionEvents;
    }

    public List<Map<String, Object>> listTools() {
        List<Map<String, Object>> tools = new ArrayList<>();
        for (ToolRegistry.Entry entry : registry.all()) {
            ToolDescriptor descriptor = entry.provider().descriptor();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", descriptor.name());
            item.put("description", descriptor.description());
            item.put("inputSchema", descriptor.inputSchema());
            item.put("kind", descriptor.kind());
            item.put("timeoutDefaultMs", descriptor.timeoutDefaultMs());
            item.put("timeoutMaxMs", descriptor.timeoutMaxMs());
            item.put("idempotent", descriptor.idempotent());
            item.put("owner", entry.owner());
            item.put("providerVersion", entry.version());
            item.put("builtin", entry.builtin());
            tools.add(item);
        }
        return tools;
    }

    public Map<String, Object> invoke(String toolName, Map<String, Object> arguments, Long requestedTimeoutMs, String idempotencyKey) throws Exception {
        return invoke(toolName, arguments, requestedTimeoutMs, idempotencyKey, ExecutionTraceContext.empty());
    }

    public Map<String, Object> invoke(String toolName, Map<String, Object> arguments, Long requestedTimeoutMs,
                                      String idempotencyKey, ExecutionTraceContext executionContext) throws Exception {
        ExecutionTraceContext trace = executionContext == null ? ExecutionTraceContext.empty() : executionContext;
        ToolRegistry.Entry entry = registry.find(toolName);
        if (entry == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TOOL_NOT_FOUND", "工具不存在: " + toolName);
        }
        ToolDescriptor descriptor = entry.provider().descriptor();
        Map<String, Object> args = arguments == null ? new LinkedHashMap<>() : new LinkedHashMap<>(arguments);
        try {
            JsonSchemaSupport.validateValue(descriptor.inputSchema(), args, "$arguments");
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "TOOL_ARGUMENT_INVALID", exception.getMessage());
        }
        long timeoutMs;
        if (requestedTimeoutMs == null) {
            timeoutMs = descriptor.timeoutDefaultMs();
        } else if (requestedTimeoutMs <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "TOOL_ARGUMENT_INVALID", "timeoutMs 必须为正数");
        } else {
            timeoutMs = Math.min(requestedTimeoutMs, descriptor.timeoutMaxMs());
        }
        String toolCallId = "tc-" + UUID.randomUUID();
        CancellationTokenImpl cancellation = new CancellationTokenImpl();
        ToolInvocation invocation = new ToolInvocation(toolCallId, descriptor.name(), args, trace.taskId(), trace.attemptId(), idempotencyKey);
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("toolCallId", toolCallId);
        record.put("toolName", descriptor.name());
        record.put("owner", entry.owner());
        record.put("providerVersion", entry.version());
        record.put("generation", entry.generation());
        record.put("status", "running");
        record.put("ok", false);
        record.put("arguments", args);
        record.put("idempotencyKey", idempotencyKey);
        record.put("startedAt", Instant.now().toString());
        record.put("finishedAt", null);
        record.put("durationMs", null);
        putTraceContext(record, trace);
        persist(record);
        Map<String, Object> startedPayload = new LinkedHashMap<>();
        startedPayload.put("toolName", descriptor.name());
        startedPayload.put("owner", entry.owner());
        startedPayload.put("providerVersion", entry.version());
        ExecutionEventPublisher.Published startedEvent = executionEvents.publish(new ExecutionEventDraft(
                ExecutionEventDraft.id("tool-call", toolCallId, "started"),
                "tool.call.started", System.currentTimeMillis(), "core.tool", "AetherEvolve",
                trace.sessionId(), trace.taskId(), trace.planId(), trace.planRevision(), trace.nodeId(), trace.attemptId(),
                null, toolCallId, trace.correlationId(), trace.causationId(), "running", startedPayload, null));
        long started = System.nanoTime();
        FutureTask<ToolResult> task = new FutureTask<>(() -> callProvider(entry, invocation, cancellation, toolCallId));
        ActiveCall active = new ActiveCall(entry.owner(), entry.generation(), cancellation, task);
        activeCalls.put(toolCallId, active);
        executor.execute(task);
        ToolResult result;
        try {
            result = task.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            cancellation.cancel();
            task.cancel(true);
            result = new ToolResult(toolCallId, ToolStatus.timedOut, false, null, 0, false,
                    new ToolError("TOOL_TIMEOUT", "工具调用超时", true), null, List.of(), List.of());
        } catch (CancellationException exception) {
            result = canceledResult(toolCallId, descriptor.kind());
        } catch (ExecutionException exception) {
            result = failedFromThrowable(toolCallId, exception.getCause());
        } catch (InterruptedException exception) {
            cancellation.cancel();
            task.cancel(true);
            Thread.currentThread().interrupt();
            result = canceledResult(toolCallId, descriptor.kind());
        } finally {
            activeCalls.remove(toolCallId);
        }
        ToolResult normalized = normalize(entry, toolCallId, result, started);
        long durationMs = (System.nanoTime() - started) / 1_000_000;
        Map<String, Object> terminalPayload = new LinkedHashMap<>();
        terminalPayload.put("toolName", descriptor.name());
        terminalPayload.put("owner", entry.owner());
        terminalPayload.put("providerVersion", entry.version());
        terminalPayload.put("ok", normalized.ok());
        terminalPayload.put("durationMs", durationMs);
        if (normalized.error() != null) {
            terminalPayload.put("errorCode", normalized.error().code());
        }
        terminalPayload.put("outputBytes", normalized.outputBytes());
        terminalPayload.put("truncated", normalized.truncated());
        ExecutionEventPublisher.Published terminalEvent = executionEvents.publish(new ExecutionEventDraft(
                ExecutionEventDraft.id("tool-call", toolCallId, "completed"),
                "tool.call.completed", System.currentTimeMillis(), "core.tool", "AetherEvolve",
                trace.sessionId(), trace.taskId(), trace.planId(), trace.planRevision(), trace.nodeId(), trace.attemptId(),
                null, toolCallId, trace.correlationId(),
                startedEvent.failed() ? trace.causationId() : startedEvent.eventId(),
                normalized.status().name(), terminalPayload, normalized.logRef()));
        record.put("status", normalized.status().name());
        record.put("ok", normalized.ok());
        record.put("output", normalized.output());
        record.put("outputBytes", normalized.outputBytes());
        record.put("truncated", normalized.truncated());
        record.put("error", normalized.error() == null ? null : errorMap(normalized.error()));
        record.put("logRef", normalized.logRef());
        record.put("artifacts", normalized.artifacts());
        record.put("usage", normalized.usage());
        record.put("finishedAt", Instant.now().toString());
        record.put("durationMs", durationMs);
        if (terminalEvent != null && !terminalEvent.failed()) {
            record.put("executionEventId", terminalEvent.eventId());
        }
        persist(record);
        log.info("tool.invoked toolCallId={} toolName={} owner={} providerVersion={} idempotencyKey={} arguments={} status={} ok={} durationMs={} output={} error={}",
                toolCallId, descriptor.name(), entry.owner(), entry.version(), idempotencyKey, args,
                normalized.status(), normalized.ok(), record.get("durationMs"), normalized.output(), normalized.error());
        return record;
    }

    private ToolResult callProvider(ToolRegistry.Entry entry, ToolInvocation invocation, CancellationTokenImpl cancellation, String toolCallId) {
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        ToolProvider provider = entry.provider();
        try {
            Thread.currentThread().setContextClassLoader(provider.getClass().getClassLoader());
            ToolResult result = provider.invoke(invocation, cancellation);
            if (result == null) {
                return ToolResult.failed("TOOL_NULL_RESULT", "插件返回空结果", false);
            }
            return result;
        } catch (Throwable throwable) {
            if (cancellation.isCancellationRequested() || throwable instanceof InterruptedException || throwable instanceof CancellationException) {
                return canceledResult(toolCallId, provider.descriptor().kind());
            }
            log.error("tool.provider.exception toolCallId={} toolName={} owner={}", toolCallId, provider.descriptor().name(), entry.owner(), throwable);
            String message = throwable.getClass().getSimpleName() + (throwable.getMessage() == null ? "" : ": " + throwable.getMessage());
            return ToolResult.failed("TOOL_FAILED", message, false);
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    private static ToolResult canceledResult(String toolCallId, ToolKind kind) {
        if (kind == ToolKind.sideEffect) {
            return new ToolResult(toolCallId, ToolStatus.unknown, false, null, 0, false,
                    new ToolError("TOOL_RESULT_UNKNOWN", "有副作用调用被中断，结果未知", false), null, List.of(), List.of());
        }
        return new ToolResult(toolCallId, ToolStatus.canceled, false, null, 0, false,
                new ToolError("TOOL_CANCELED", "工具调用已取消", true), null, List.of(), List.of());
    }

    private static ToolResult failedFromThrowable(String toolCallId, Throwable throwable) {
        String message = throwable == null ? "unknown failure" : throwable.getClass().getSimpleName() + (throwable.getMessage() == null ? "" : ": " + throwable.getMessage());
        return new ToolResult(toolCallId, ToolStatus.failed, false, null, 0, false,
                new ToolError("TOOL_FAILED", message, false), null, List.of(), List.of());
    }

    private ToolResult normalize(ToolRegistry.Entry entry, String toolCallId, ToolResult result, long started) {
        ToolStatus status = result.status() == null ? (result.ok() ? ToolStatus.succeeded : ToolStatus.failed) : result.status();
        boolean ok = status == ToolStatus.succeeded && result.ok();
        long outputBytes = result.outputBytes();
        boolean truncated = result.truncated();
        Object output = result.output();
        String logRef = result.logRef();
        if (output != null) {
            try {
                byte[] encoded = mapper.writeValueAsBytes(output);
                outputBytes = outputBytes > 0 ? outputBytes : encoded.length;
                if (encoded.length > PREVIEW_BYTES && !truncated) {
                    Path outputFile = callLogDir().resolve(toolCallId + ".output.json");
                    Files.createDirectories(outputFile.getParent());
                    Files.write(outputFile, encoded);
                    int half = PREVIEW_BYTES / 2;
                    output = new String(encoded, 0, half, StandardCharsets.UTF_8) + "\n...[truncated " + (encoded.length - PREVIEW_BYTES) + " bytes]...\n"
                            + new String(encoded, encoded.length - half, half, StandardCharsets.UTF_8);
                    truncated = true;
                    logRef = workRoot.path().relativize(outputFile).toString().replace('\\', '/');
                }
            } catch (Exception ignored) {
            }
        }
        return new ToolResult(toolCallId, status, ok, output, outputBytes, truncated, result.error(), logRef, result.artifacts(), result.usage());
    }

    public void cancelGeneration(String pluginId, String generation) {
        for (ActiveCall call : activeCalls.values()) {
            if (call.owner.equals(pluginId) && (generation == null || call.generation.equals(generation))) {
                call.cancellation.cancel();
                call.task.cancel(true);
            }
        }
    }

    public Map<String, Object> getCall(String toolCallId) throws Exception {
        Path file = callsDir().resolve(toolCallId + ".json");
        if (!Files.isRegularFile(file)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "工具调用不存在: " + toolCallId);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> record = mapper.readValue(file.toFile(), Map.class);
        return record;
    }

    /**
     * Read-only, newest-first summary listing for the operator observability
     * page. Full output stays behind the existing single-call endpoint so a
     * table refresh never has to load every tool result into memory.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> listCalls(int requestedLimit, String taskId, String status, String toolName) throws Exception {
        int limit = Math.max(1, Math.min(requestedLimit, 200));
        String cleanTask = cleanFilter(taskId);
        String cleanStatus = cleanFilter(status);
        String cleanToolName = cleanFilter(toolName);
        List<Map<String, Object>> matched = new ArrayList<>();
        int skippedFiles = 0;
        Path dir = callsDir();
        if (Files.isDirectory(dir)) {
            try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.json")) {
                for (Path file : files) {
                    if (!Files.isRegularFile(file)) {
                        continue;
                    }
                    Map<String, Object> record;
                    try {
                        record = mapper.readValue(file.toFile(), Map.class);
                    } catch (Exception exception) {
                        skippedFiles++;
                        log.debug("tool.call.list.skipped file={} reason={}", file.getFileName(), exception.getClass().getSimpleName());
                        continue;
                    }
                    if (cleanTask != null && !cleanTask.equals(record.get("taskId"))) {
                        continue;
                    }
                    if (cleanStatus != null && (record.get("status") == null
                            || !cleanStatus.equalsIgnoreCase(String.valueOf(record.get("status"))))) {
                        continue;
                    }
                    if (cleanToolName != null && !cleanToolName.equals(record.get("toolName"))) {
                        continue;
                    }
                    matched.add(record);
                }
            }
        }
        matched.sort((left, right) -> {
            int started = String.valueOf(right.getOrDefault("startedAt", ""))
                    .compareTo(String.valueOf(left.getOrDefault("startedAt", "")));
            if (started != 0) {
                return started;
            }
            return String.valueOf(right.getOrDefault("toolCallId", ""))
                    .compareTo(String.valueOf(left.getOrDefault("toolCallId", "")));
        });
        Map<String, Object> counts = new LinkedHashMap<>();
        for (Map<String, Object> record : matched) {
            String key = String.valueOf(record.getOrDefault("status", "unknown"));
            Object previous = counts.get(key);
            counts.put(key, previous instanceof Number number ? number.intValue() + 1 : 1);
        }
        int total = matched.size();
        List<Map<String, Object>> page = new ArrayList<>();
        for (Map<String, Object> record : matched.subList(0, Math.min(limit, total))) {
            Map<String, Object> summary = new LinkedHashMap<>(record);
            summary.remove("output");
            summary.remove("logRef");
            summary.remove("artifacts");
            page.add(summary);
        }
        Map<String, Object> filters = new LinkedHashMap<>();
        if (cleanTask != null) {
            filters.put("taskId", cleanTask);
        }
        if (cleanStatus != null) {
            filters.put("status", cleanStatus);
        }
        if (cleanToolName != null) {
            filters.put("toolName", cleanToolName);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("total", total);
        response.put("returned", page.size());
        response.put("limit", limit);
        response.put("counts", counts);
        response.put("skippedFiles", skippedFiles);
        response.put("filters", filters);
        response.put("calls", page);
        return response;
    }

    private static String cleanFilter(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private void persist(Map<String, Object> record) throws Exception {
        Path target = callsDir().resolve(record.get("toolCallId") + ".json");
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), ".tool-call-", ".tmp");
        try {
            mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), record);
            replaceWithRetry(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Windows 上短生命周期扫描器/索引器会瞬时占用刚写完的文件，导致
     * ATOMIC_MOVE 抛出 AccessDeniedException。这里只对这类瞬时文件系统错误
     * 做很短的重试；持续失败仍然抛出，不能把未落盘的调用伪装成成功记录。
     */
    private static void replaceWithRetry(Path temporary, Path target) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                try {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException exception) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (java.nio.file.FileSystemException exception) {
                if (attempt >= 5) {
                    throw exception;
                }
                Thread.sleep(25L * attempt);
            }
        }
    }

    private Path callsDir() {
        return workRoot.path().resolve(".aether/tool-calls");
    }

    private Path callLogDir() {
        return workRoot.path().resolve(".aether/logs/tool-calls");
    }

    private static Map<String, Object> errorMap(ToolError error) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("code", error.code());
        value.put("message", error.message());
        value.put("retryable", error.retryable());
        return value;
    }

    private static void putTraceContext(Map<String, Object> record, ExecutionTraceContext trace) {
        if (trace.sessionId() != null) record.put("sessionId", trace.sessionId());
        if (trace.taskId() != null) record.put("taskId", trace.taskId());
        if (trace.planId() != null) record.put("planId", trace.planId());
        if (trace.planRevision() != null) record.put("planRevision", trace.planRevision());
        if (trace.nodeId() != null) record.put("nodeId", trace.nodeId());
        if (trace.attemptId() != null) record.put("attemptId", trace.attemptId());
        if (trace.correlationId() != null) record.put("correlationId", trace.correlationId());
        if (trace.causationId() != null) record.put("causationId", trace.causationId());
    }

    @PreDestroy
    public void shutdown() {
        for (ActiveCall call : activeCalls.values()) {
            call.cancellation.cancel();
            call.task.cancel(true);
        }
        executor.shutdownNow();
    }

    private static final class ActiveCall {
        private final String owner;
        private final String generation;
        private final CancellationTokenImpl cancellation;
        private final FutureTask<ToolResult> task;

        private ActiveCall(String owner, String generation, CancellationTokenImpl cancellation, FutureTask<ToolResult> task) {
            this.owner = owner;
            this.generation = generation;
            this.cancellation = cancellation;
            this.task = task;
        }
    }
}
