package com.zhiyong.HuJing.AetherEvolve;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@Service
public class ExecService {

    private static final Logger log = LoggerFactory.getLogger(ExecService.class);
    private static final int DEFAULT_MAX_OUTPUT_BYTES = 65536;
    private static final long DEFAULT_TIMEOUT_MS = 300000;
    private final Map<String, Operation> operationsByKey = new ConcurrentHashMap<>();
    private final Map<String, Operation> operationsById = new ConcurrentHashMap<>();
    private final WorkRoot workRoot;

    public ExecService(WorkRoot workRoot) {
        this.workRoot = workRoot;
    }

    public record Operation(String requestHash, String operationId, String state, Map<String, Object> response) {
    }

    public Map<String, Object> execute(String idempotencyKey, String script, String workdir, Long timeoutMs) throws Exception {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "需要 Idempotency-Key");
        }
        if (script == null || script.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "script 不能为空");
        }
        long timeout = timeoutMs == null ? DEFAULT_TIMEOUT_MS : timeoutMs;
        if (timeout <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "timeoutMs 必须为正数");
        }
        String directory = workdir == null || workdir.isBlank() ? "." : workdir;
        String requestHash = sha256(script + "\u0000" + directory + "\u0000" + timeout);
        Operation existing = operationsByKey.get(idempotencyKey);
        if (existing != null) {
            if (!existing.requestHash().equals(requestHash)) {
                throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", "同一 Idempotency-Key 对应不同请求");
            }
            if ("RUNNING".equals(existing.state())) {
                return Map.of("ok", true, "status", "running", "operationId", existing.operationId());
            }
            return existing.response();
        }
        String operationId = "op-" + UUID.randomUUID();
        Operation running = new Operation(requestHash, operationId, "RUNNING", null);
        if (operationsByKey.putIfAbsent(idempotencyKey, running) != null) {
            return execute(idempotencyKey, script, workdir, timeoutMs);
        }
        operationsById.put(operationId, running);
        try {
            Map<String, Object> result = run(operationId, script, directory, timeout);
            Operation done = new Operation(requestHash, operationId, "DONE", result);
            operationsByKey.put(idempotencyKey, done);
            operationsById.put(operationId, done);
            return result;
        } catch (Exception exception) {
            operationsByKey.remove(idempotencyKey, running);
            operationsById.remove(operationId, running);
            throw exception;
        }
    }

    public Map<String, Object> getOperation(String operationId) {
        Operation operation = operationsById.get(operationId);
        if (operation == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "操作不存在");
        }
        if ("RUNNING".equals(operation.state())) {
            return Map.of("ok", true, "status", "running", "operationId", operationId);
        }
        return operation.response();
    }

    private Map<String, Object> run(String operationId, String script, String workdir, long timeoutMs) throws Exception {
        Path root = workRoot.path();
        Path given = Path.of(workdir);
        Path dir = (given.isAbsolute() ? given : root.resolve(given)).normalize();
        if (!Files.isDirectory(dir)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PATH", "workdir 不是目录");
        }
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        ProcessBuilder builder = windows
                ? new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script)
                : new ProcessBuilder("/bin/sh", "-lc", script);
        builder.directory(dir.toFile());
        Path logDir = root.resolve(".aether/logs/operations");
        Files.createDirectories(logDir);
        Path stdoutFile = logDir.resolve(operationId + ".stdout.log");
        Path stderrFile = logDir.resolve(operationId + ".stderr.log");
        long started = System.nanoTime();
        Process process = builder.start();
        boolean timedOut = false;
        boolean killed = false;
        long stdoutBytes;
        long stderrBytes;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Long> outFuture = executor.submit(() -> capture(process.getInputStream(), stdoutFile));
            Future<Long> errFuture = executor.submit(() -> capture(process.getErrorStream(), stderrFile));
            try {
                if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                    timedOut = true;
                    process.descendants().forEach(ProcessHandle::destroyForcibly);
                    process.destroyForcibly();
                    killed = process.waitFor(5, TimeUnit.SECONDS);
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw exception;
            }
            stdoutBytes = outFuture.get(30, TimeUnit.SECONDS);
            stderrBytes = errFuture.get(30, TimeUnit.SECONDS);
        }
        Integer exitCode = process.isAlive() ? null : process.exitValue();
        long durationMs = (System.nanoTime() - started) / 1_000_000;
        String stdout = preview(stdoutFile, stdoutBytes);
        String stderr = preview(stderrFile, stderrBytes);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("operationId", operationId);
        body.put("status", timedOut ? "timed_out" : "completed");
        body.put("exitCode", timedOut ? null : exitCode);
        body.put("signal", null);
        body.put("timedOut", timedOut);
        body.put("killed", killed);
        body.put("stdout", stdout);
        body.put("stderr", stderr);
        body.put("stdoutBytes", stdoutBytes);
        body.put("stderrBytes", stderrBytes);
        body.put("stdoutTruncated", stdoutBytes > DEFAULT_MAX_OUTPUT_BYTES);
        body.put("stderrTruncated", stderrBytes > DEFAULT_MAX_OUTPUT_BYTES);
        body.put("stdoutLog", ".aether/logs/operations/" + operationId + ".stdout.log");
        body.put("stderrLog", ".aether/logs/operations/" + operationId + ".stderr.log");
        body.put("durationMs", durationMs);
        log.info("exec operationId={} workdir={} timeoutMs={} exit={} timedOut={} killed={} script={} stdout={} stderr={}", operationId, dir, timeoutMs, exitCode, timedOut, killed, script, stdout, stderr);
        return body;
    }

    private long capture(InputStream input, Path output) throws Exception {
        long total = 0;
        try (InputStream in = input; OutputStream out = Files.newOutputStream(output, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
            byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                out.write(buffer, 0, read);
                total += read;
            }
        }
        return total;
    }

    private String preview(Path file, long size) throws Exception {
        if (size <= DEFAULT_MAX_OUTPUT_BYTES) {
            return Files.readString(file);
        }
        int half = DEFAULT_MAX_OUTPUT_BYTES / 2;
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            ByteBuffer first = ByteBuffer.allocate(half);
            channel.read(first, 0);
            ByteBuffer last = ByteBuffer.allocate(half);
            channel.read(last, size - half);
            return new String(first.array(), java.nio.charset.StandardCharsets.UTF_8).stripTrailing()
                    + "\n...[truncated " + (size - DEFAULT_MAX_OUTPUT_BYTES) + " bytes]...\n"
                    + new String(last.array(), java.nio.charset.StandardCharsets.UTF_8).stripLeading();
        }
    }

    private String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
}
