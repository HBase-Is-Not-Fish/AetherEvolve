package com.zhiyong.HuJing.AetherEvolve.execution;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import tools.jackson.databind.ObjectMapper;

/**
 * Durable side channel for execution-event write failures. It deliberately never stores event payloads or credentials.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Component
public class ExecutionIngestHealthStore {
    private static final Logger log = LoggerFactory.getLogger(ExecutionIngestHealthStore.class);
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;

    public ExecutionIngestHealthStore(WorkRoot workRoot, ObjectMapper mapper) {
        this.workRoot = workRoot;
        this.mapper = mapper;
    }

    public synchronized void recordFailure(ExecutionEventDraft draft, Throwable throwable) {
        Map<String, Object> failure = new LinkedHashMap<>();
        failure.put("recordedAt", Instant.now().toString());
        failure.put("eventId", draft == null ? null : draft.eventId());
        failure.put("type", draft == null ? null : draft.type());
        failure.put("source", draft == null ? null : draft.source());
        failure.put("errorType", throwable == null ? "unknown" : throwable.getClass().getSimpleName());
        String message = throwable == null ? null : throwable.getMessage();
        if (message != null && !message.isBlank()) {
            failure.put("error", message.length() > 300 ? message.substring(0, 300) : message.replace('\r', ' ').replace('\n', ' '));
        }
        try {
            Path file = failureFile();
            Files.createDirectories(file.getParent());
            Files.writeString(file, mapper.writeValueAsString(failure) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception exception) {
            log.error("execution.ingest.failure_journal.write_failed eventId={} reason={}",
                    draft == null ? null : draft.eventId(), exception.toString());
        }
    }

    public synchronized Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<>();
        Path file = failureFile();
        if (!Files.isRegularFile(file)) {
            result.put("available", true);
            result.put("writeFailures", 0);
            result.put("lastFailure", null);
            return result;
        }
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8).stream().filter(line -> !line.isBlank()).toList();
            result.put("available", true);
            result.put("writeFailures", lines.size());
            if (!lines.isEmpty()) {
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> last = mapper.readValue(lines.get(lines.size() - 1), Map.class);
                    result.put("lastFailure", last);
                    result.put("lastFailureReadable", true);
                } catch (Exception exception) {
                    result.put("lastFailure", null);
                    result.put("lastFailureReadable", false);
                }
            } else {
                result.put("lastFailure", null);
            }
            return result;
        } catch (Exception exception) {
            result.put("available", false);
            result.put("writeFailures", null);
            result.put("lastFailure", null);
            result.put("error", "无法读取执行事件失败日志: " + exception.getClass().getSimpleName());
            return result;
        }
    }

    private Path failureFile() {
        return workRoot.path().resolve(".aether/execution/ingest-failures.jsonl");
    }
}
