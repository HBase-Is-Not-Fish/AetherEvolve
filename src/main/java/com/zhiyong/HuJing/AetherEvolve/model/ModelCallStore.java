package com.zhiyong.HuJing.AetherEvolve.model;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import tools.jackson.databind.ObjectMapper;

/**
 * Plain JSON per-call model records (request summary + normalized response + usage). 0.0.5 layers the core token ledger on top.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Component
public class ModelCallStore {
    private static final Pattern CALL_ID = Pattern.compile("^mc-[A-Za-z0-9-]{8,80}$");
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;

    public ModelCallStore(WorkRoot workRoot, ObjectMapper mapper) {
        this.workRoot = workRoot;
        this.mapper = mapper;
    }

    private Path directory() {
        return workRoot.path().resolve(".aether/model-calls");
    }

    public synchronized void save(String callId, Map<String, Object> record) {
        if (!CALL_ID.matcher(callId).matches()) {
            throw new IllegalArgumentException("invalid model call id");
        }
        try {
            Path directory = directory();
            Files.createDirectories(directory);
            Path target = directory.resolve(callId + ".json");
            Path tmp = directory.resolve(callId + ".json.tmp-" + ProcessHandle.current().pid());
            Files.writeString(tmp, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(record), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception exception) {
            throw new IllegalStateException("保存模型调用记录失败: " + exception.getMessage(), exception);
        }
    }

    public synchronized Map<String, Object> get(String callId) {
        if (!CALL_ID.matcher(callId).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CALL_ID_INVALID", "callId格式不合法");
        }
        Path file = directory().resolve(callId + ".json");
        if (!Files.isRegularFile(file)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "MODEL_CALL_NOT_FOUND", "模型调用记录不存在: " + callId);
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> value = mapper.readValue(Files.readString(file), Map.class);
            return value;
        } catch (Exception exception) {
            throw new IllegalStateException("读取模型调用记录失败: " + exception.getMessage(), exception);
        }
    }

    public synchronized List<Map<String, Object>> recent(int limit) {
        List<Map<String, Object>> result = new ArrayList<>();
        Path directory = directory();
        if (!Files.isDirectory(directory)) {
            return result;
        }
        try (var stream = Files.list(directory)) {
            List<Path> files = stream.filter(path -> path.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparingLong((Path path) -> path.toFile().lastModified()).reversed())
                    .limit(Math.max(1, Math.min(limit, 200))).toList();
            for (Path file : files) {
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> value = mapper.readValue(Files.readString(file), Map.class);
                    Map<String, Object> summary = new LinkedHashMap<>();
                    for (String key : List.of("callId", "status", "providerId", "providerSource", "model", "stream", "startedAt", "endedAt", "durationMs", "usage", "attribution", "routing", "pricing", "tokenLedgerRecorded", "error")) {
                        if (value.containsKey(key)) summary.put(key, value.get(key));
                    }
                    result.add(summary);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception exception) {
            throw new IllegalStateException("列出模型调用记录失败: " + exception.getMessage(), exception);
        }
        return result;
    }
}
