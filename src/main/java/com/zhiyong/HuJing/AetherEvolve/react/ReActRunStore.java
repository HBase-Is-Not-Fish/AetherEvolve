package com.zhiyong.HuJing.AetherEvolve.react;

import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import tools.jackson.databind.ObjectMapper;

/**
 * Durable JSON store for ReAct runs. Each run is one atomic file under &lt;workRoot&gt;/.aether/react/runs so a
 * paused or interrupted run can be inspected and resumed after a process restart without replaying completed tools.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-30
 */
@Component
public class ReActRunStore {
    private static final Logger log = LoggerFactory.getLogger(ReActRunStore.class);
    private static final Pattern RUN_ID = Pattern.compile("^react-[A-Za-z0-9-]{1,80}$");
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;

    public ReActRunStore(WorkRoot workRoot, ObjectMapper mapper) {
        this.workRoot = workRoot;
        this.mapper = mapper;
    }

    public synchronized void save(Map<String, Object> run) throws Exception {
        String runId = String.valueOf(run.get("runId"));
        validateId(runId);
        Path dir = runsDir();
        Files.createDirectories(dir);
        Path target = dir.resolve(runId + ".json");
        Path temporary = Files.createTempFile(dir, ".react-run-", ".tmp");
        try {
            mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), run);
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public synchronized Map<String, Object> load(String runId) {
        validateId(runId);
        Path file = runsDir().resolve(runId + ".json");
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> run = mapper.readValue(file.toFile(), LinkedHashMap.class);
            return run;
        } catch (Exception exception) {
            log.warn("react.run.load_failed runId={} reason={}", runId, exception.toString());
            return null;
        }
    }

    /**
     * Load all readable runs newest-first. Corrupt/unreadable files are skipped with a warning; they never block the core.
     */
    public synchronized List<Map<String, Object>> listAll() {
        Path dir = runsDir();
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<Map<String, Object>> runs = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(path -> path.getFileName().toString().endsWith(".json")).forEach(path -> {
                String name = path.getFileName().toString();
                String runId = name.substring(0, name.length() - ".json".length());
                try {
                    if (!RUN_ID.matcher(runId).matches()) {
                        return;
                    }
                    @SuppressWarnings("unchecked")
                    Map<String, Object> run = mapper.readValue(path.toFile(), LinkedHashMap.class);
                    if (run != null && run.get("runId") != null) {
                        runs.add(run);
                    }
                } catch (Exception exception) {
                    log.warn("react.run.scan_skipped file={} reason={}", name, exception.toString());
                }
            });
        } catch (Exception exception) {
            log.warn("react.run.list_failed reason={}", exception.toString());
        }
        runs.sort(Comparator.comparing((Map<String, Object> run) -> String.valueOf(run.getOrDefault("createdAt", "")))
                .reversed());
        return runs;
    }

    public Path runsDir() {
        return workRoot.path().resolve(".aether/react/runs");
    }

    private static void validateId(String runId) {
        if (runId == null || !RUN_ID.matcher(runId).matches()) {
            throw new IllegalArgumentException("invalid react runId");
        }
    }
}
