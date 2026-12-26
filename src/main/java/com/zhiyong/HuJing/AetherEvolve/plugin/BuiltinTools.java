package com.zhiyong.HuJing.AetherEvolve.plugin;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.zhiyong.HuJing.AetherEvolve.ExecService;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.CancellationToken;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolInvocation;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolKind;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolResult;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@Component
public class BuiltinTools {
    public BuiltinTools(ToolRegistry registry, ExecService execService, WorkRoot workRoot) {
        registry.registerBuiltin(new SystemInfoTool(workRoot));
        registry.registerBuiltin(new FileReadTool(workRoot));
        registry.registerBuiltin(new FileWriteTool(workRoot));
        registry.registerBuiltin(new CommandTool(execService));
    }

    private static Map<String, Object> objectSchema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        if (!required.isEmpty()) {
            schema.put("required", required);
        }
        return schema;
    }

    private static Map<String, Object> property(String type) {
        return Map.of("type", type);
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return result;
    }

    private static final class SystemInfoTool implements ToolProvider {
        private final WorkRoot workRoot;
        private final ToolDescriptor descriptor = new ToolDescriptor("system-info", "读取当前节点真实的OS、JDK、内存与工作根信息",
                objectSchema(new LinkedHashMap<>(), List.of()), ToolKind.read, 5000, 30000, true);

        private SystemInfoTool(WorkRoot workRoot) {
            this.workRoot = workRoot;
        }

        @Override
        public ToolDescriptor descriptor() {
            return descriptor;
        }

        @Override
        public ToolResult invoke(ToolInvocation invocation, CancellationToken cancellation) {
            Runtime runtime = Runtime.getRuntime();
            Map<String, Object> output = map(
                    "os", System.getProperty("os.name"), "osVersion", System.getProperty("os.version"),
                    "osArch", System.getProperty("os.arch"), "javaVersion", System.getProperty("java.version"),
                    "javaVendor", System.getProperty("java.vendor"), "availableProcessors", runtime.availableProcessors(),
                    "maxMemoryBytes", runtime.maxMemory(), "freeMemoryBytes", runtime.freeMemory(),
                    "workRoot", workRoot.path().toString(), "coreVersion", com.zhiyong.HuJing.AetherEvolve.CoreVersion.VERSION);
            return ToolResult.succeeded(output);
        }
    }

    private static final class FileReadTool implements ToolProvider {
        private final WorkRoot workRoot;
        private final ToolDescriptor descriptor = new ToolDescriptor("file-read", "读取工作根内文本文件的有界预览",
                objectSchema(map("path", property("string"), "maxBytes", Map.of("type", "integer", "minimum", 1, "maximum", 1048576)),
                        List.of("path")), ToolKind.read, 5000, 30000, true);

        private FileReadTool(WorkRoot workRoot) {
            this.workRoot = workRoot;
        }

        @Override
        public ToolDescriptor descriptor() {
            return descriptor;
        }

        @Override
        public ToolResult invoke(ToolInvocation invocation, CancellationToken cancellation) throws Exception {
            cancellation.throwIfCancelled();
            Object rawPath = invocation.arguments().get("path");
            if (!(rawPath instanceof String path) || path.isBlank()) {
                return ToolResult.failed("TOOL_ARGUMENT_INVALID", "path 不能为空", false);
            }
            Path target = workRoot.resolve(path);
            if (!Files.isRegularFile(target)) {
                return ToolResult.failed("FILE_NOT_FOUND", "文件不存在或不是普通文件", false);
            }
            int maxBytes = invocation.arguments().get("maxBytes") instanceof Number number ? ((Number) number).intValue() : 65536;
            long total = Files.size(target);
            int readLength = (int) Math.min(total, maxBytes);
            byte[] bytes;
            try (InputStream input = Files.newInputStream(target)) {
                bytes = input.readNBytes(readLength);
            }
            Map<String, Object> output = map("path", path, "bytes", total, "returnedBytes", bytes.length,
                    "truncated", total > bytes.length, "encoding", "utf-8", "text", new String(bytes, StandardCharsets.UTF_8));
            return ToolResult.succeeded(output);
        }
    }

    private static final class FileWriteTool implements ToolProvider {
        private final WorkRoot workRoot;
        private final ToolDescriptor descriptor = new ToolDescriptor("file-write", "按UTF-8文本原子写入工作根文件并返回SHA-256",
                objectSchema(map("path", property("string"), "content", property("string")), List.of("path", "content")),
                ToolKind.ensure, 10000, 120000, true);

        private FileWriteTool(WorkRoot workRoot) {
            this.workRoot = workRoot;
        }

        @Override
        public ToolDescriptor descriptor() {
            return descriptor;
        }

        @Override
        public ToolResult invoke(ToolInvocation invocation, CancellationToken cancellation) throws Exception {
            cancellation.throwIfCancelled();
            if (!(invocation.arguments().get("path") instanceof String givenPath) || givenPath.isBlank()
                    || !(invocation.arguments().get("content") instanceof String content)) {
                return ToolResult.failed("TOOL_ARGUMENT_INVALID", "需要字符串 path 与 content", false);
            }
            Path target = workRoot.resolve(givenPath);
            if (Files.isDirectory(target)) {
                return ToolResult.failed("INVALID_PATH", "目标路径是目录", false);
            }
            Path parent = target.getParent();
            Files.createDirectories(parent);
            Path temporary = Files.createTempFile(parent, ".aether-tool-write-", ".tmp");
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            try {
                Files.write(temporary, bytes);
                boolean replaced = Files.exists(target);
                try {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException exception) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
                String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                return ToolResult.succeeded(map("path", givenPath, "bytes", bytes.length, "sha256", sha, "replaced", replaced));
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
    }

    private static final class CommandTool implements ToolProvider {
        private final ExecService execService;
        private final ToolDescriptor descriptor = new ToolDescriptor("command", "执行真实本机命令/脚本（PowerShell或/bin/sh），返回stdout/stderr/exitCode",
                objectSchema(map("script", property("string"), "workdir", property("string"),
                        "timeoutMs", Map.of("type", "integer", "minimum", 1, "maximum", 3600000)), List.of("script")),
                ToolKind.sideEffect, 300000, 3600000, true);

        private CommandTool(ExecService execService) {
            this.execService = execService;
        }

        @Override
        public ToolDescriptor descriptor() {
            return descriptor;
        }

        @Override
        public ToolResult invoke(ToolInvocation invocation, CancellationToken cancellation) throws Exception {
            Object rawScript = invocation.arguments().get("script");
            if (!(rawScript instanceof String script) || script.isBlank()) {
                return ToolResult.failed("TOOL_ARGUMENT_INVALID", "script 不能为空", false);
            }
            String workdir = invocation.arguments().get("workdir") instanceof String value ? value : ".";
            Long timeout = invocation.arguments().get("timeoutMs") instanceof Number number ? ((Number) number).longValue() : null;
            String key = invocation.idempotencyKey() == null ? invocation.toolCallId() : invocation.idempotencyKey();
            Map<String, Object> output = execService.execute(key, script, workdir, timeout);
            Object status = output.get("status");
            if ("timed_out".equals(status)) {
                return new ToolResult(invocation.toolCallId(), com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolStatus.timedOut, false,
                        output, 0, false, new com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolError("TOOL_TIMEOUT", "command timed out", true),
                        String.valueOf(output.get("stdoutLog")), List.of(), List.of());
            }
            Object exit = output.get("exitCode");
            if (exit instanceof Number number && number.intValue() != 0) {
                return new ToolResult(invocation.toolCallId(), com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolStatus.failed, false,
                        output, 0, false, new com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolError("EXIT_NONZERO", "exit code " + number, false),
                        String.valueOf(output.get("stdoutLog")), List.of(), List.of());
            }
            return ToolResult.succeeded(output);
        }
    }
}
