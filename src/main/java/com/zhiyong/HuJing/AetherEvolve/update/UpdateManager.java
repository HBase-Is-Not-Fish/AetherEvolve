package com.zhiyong.HuJing.AetherEvolve.update;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.CoreVersion;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import com.zhiyong.HuJing.AetherEvolve.boot.AetherSupervisor;
import com.zhiyong.HuJing.AetherEvolve.boot.UpdateStateFile;
import tools.jackson.databind.ObjectMapper;

/**
 * Versioned artifact store, safe package inspection, explicit preflight and atomic activation pointer.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-27
 */
@Service
public class UpdateManager {
    private static final Logger log = LoggerFactory.getLogger(UpdateManager.class);
    public static final String SCHEMA_SUPPORT = "aether-release.v1";
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;
    private final ReleasePackageInspector inspector;
    private final Path updateRoot;
    private final long preflightTimeoutSeconds;
    private final Object lock = new Object();

    public UpdateManager(WorkRoot workRoot, ObjectMapper mapper, ReleasePackageInspector inspector,
                         @Value("${aether.update.root:}") String configuredRoot,
                         @Value("${aether.update.preflight-timeout-seconds:40}") long preflightTimeoutSeconds) {
        this.workRoot = workRoot;
        this.mapper = mapper;
        this.inspector = inspector;
        Path root = configuredRoot == null || configuredRoot.isBlank()
                ? workRoot.path().resolve(".aether/updates")
                : Path.of(configuredRoot);
        this.updateRoot = root.toAbsolutePath().normalize();
        this.preflightTimeoutSeconds = Math.max(10, Math.min(120, preflightTimeoutSeconds));
    }

    public Path updateRoot() {
        return updateRoot;
    }

    private void ensureDirectories() {
        try {
            Files.createDirectories(updateRoot.resolve("versions"));
            Files.createDirectories(updateRoot.resolve("tmp"));
            Files.createDirectories(updateRoot.resolve("preflight"));
        } catch (IOException exception) {
            throw new IllegalStateException("无法创建更新目录: " + exception.getMessage(), exception);
        }
    }

    public Map<String, Object> status() {
        ensureDirectories();
        synchronized (lock) {
            UpdateStateFile.State state = stateWithBaseline();
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("ok", true);
            response.put("currentVersion", CoreVersion.VERSION);
            response.put("supervisorMode", Boolean.getBoolean("aether.supervisor"));
            response.put("updateRoot", updateRoot.toString());
            response.put("active", entryView(state.active()));
            response.put("previous", entryView(state.previous()));
            response.put("lastFailed", entryView(state.lastFailed()));
            response.put("lastFailedReason", state.lastFailedReason());
            response.put("updatedAt", state.updatedAt());
            response.put("supportedKinds", List.of("core"));
            response.put("reservedKinds", List.of("plugin", "plugin-library"));
            response.put("schemaVersions", List.of(ReleasePackageInspector.SCHEMA_VERSION));
            response.put("packageFormat", Map.of("schema", SCHEMA_SUPPORT, "archive", "zip", "manifest", "aether-release.json", "legacyZipSupported", true, "maxBytes", ReleasePackageInspector.MAX_PACKAGE_BYTES));
            response.put("installed", installedVersions());
            response.put("history", recentHistory(20));
            response.put("notes", List.of(
                    "预验在独立JVM/临时端口/workRoot运行候选版本，通过health+version确认后才原子切换活动指针。",
                    "supervisor模式激活后自动重启；启动失败或超时由supervisor自动切回上一版并重启。",
                    "未使用supervisor直接java -jar启动时，激活只写指针并返回restartRequired=true。",
                    "插件库包规范已预埋并经格式校验；本版只安装core，plugin/plugin-library返回501明确未启用。"));
            return response;
        }
    }

    private UpdateStateFile.State stateWithBaseline() {
        UpdateStateFile.State state = UpdateStateFile.load(updateRoot);
        if (UpdateStateFile.valid(state.active())) {
            return state;
        }
        UpdateStateFile.Entry baseline = bundledBaseline();
        if (baseline != null) {
            UpdateStateFile.Entry previous = UpdateStateFile.valid(state.previous()) && !same(state.previous(), baseline) ? state.previous() : null;
            UpdateStateFile.State repaired = new UpdateStateFile.State(baseline, previous, state.lastFailed(), state.lastFailedReason(), Instant.now().toString());
            UpdateStateFile.save(updateRoot, repaired);
            return repaired;
        }
        return state;
    }

    private UpdateStateFile.Entry bundledBaseline() {
        String path = System.getProperty("aether.bundled.jar");
        if (path == null || path.isBlank()) {
            return null;
        }
        Path jar = Path.of(path).toAbsolutePath().normalize();
        if (!Files.isRegularFile(jar)) {
            return null;
        }
        try {
            return new UpdateStateFile.Entry(CoreVersion.VERSION, jar.toString(), UpdateStateFile.sha256(jar));
        } catch (Exception exception) {
            return null;
        }
    }

    private static boolean same(UpdateStateFile.Entry left, UpdateStateFile.Entry right) {
        return left != null && right != null && left.version().equals(right.version()) && left.sha256().equalsIgnoreCase(right.sha256());
    }

    private Map<String, Object> entryView(UpdateStateFile.Entry entry) {
        if (entry == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("version", entry.version());
        map.put("sha256", entry.sha256());
        map.put("path", entry.path());
        return map;
    }

    private List<Map<String, Object>> installedVersions() {
        List<Map<String, Object>> result = new ArrayList<>();
        Path versions = updateRoot.resolve("versions");
        if (!Files.isDirectory(versions)) {
            return result;
        }
        try (var stream = Files.list(versions)) {
            for (Path versionDir : stream.filter(Files::isDirectory).sorted(Comparator.comparing(path -> path.getFileName().toString())).toList()) {
                String version = versionDir.getFileName().toString();
                Path jar = versionDir.resolve("aether-" + version + ".jar");
                if (!Files.isRegularFile(jar)) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("version", version);
                item.put("sha256", UpdateStateFile.sha256(jar));
                item.put("bytes", Files.size(jar));
                item.put("source", readMetadata(versionDir).get("source"));
                item.put("legacy", readMetadata(versionDir).getOrDefault("legacy", false));
                result.add(item);
            }
        } catch (Exception exception) {
            log.warn("update.list.failed reason={}", exception.toString());
        }
        return result;
    }

    private Map<String, Object> readMetadata(Path versionDir) {
        Path metadata = versionDir.resolve("package-info.json");
        if (!Files.isRegularFile(metadata)) {
            return Map.of();
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> value = mapper.readValue(Files.readString(metadata), Map.class);
            return value;
        } catch (Exception exception) {
            return Map.of();
        }
    }

    public Map<String, Object> installUpload(InputStream input, String originalName, String expectedSha, boolean activate) {
        ensureDirectories();
        Path temporary = updateRoot.resolve("tmp/upload-" + UUID.randomUUID() + ".zip");
        try {
            copyLimited(input, temporary, ReleasePackageInspector.MAX_PACKAGE_BYTES);
            return installArchive(temporary, "upload:" + (originalName == null ? "package.zip" : originalName), expectedSha, activate);
        } finally {
            deleteQuietly(temporary);
        }
    }

    public Map<String, Object> installDownload(String url, String expectedSha, boolean activate) {
        ensureDirectories();
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url.trim());
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UPDATE_URL_INVALID", "更新包URL不合法");
        }
        if (!Set.of("http", "https").contains(uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT)) || uri.getHost() == null || uri.getUserInfo() != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UPDATE_URL_INVALID", "只允许http://或https://的普通URL，且不能包含userinfo");
        }
        Path temporary = updateRoot.resolve("tmp/download-" + UUID.randomUUID() + ".zip");
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build();
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(120))
                    .header("User-Agent", "AetherEvolve-updater/" + CoreVersion.VERSION).GET().build();
            HttpResponse<InputStream> response;
            try {
                response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (Exception exception) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "UPDATE_DOWNLOAD_FAILED", "下载失败: " + exception.getMessage(), true);
            }
            try (InputStream body = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new ApiException(HttpStatus.BAD_GATEWAY, "UPDATE_DOWNLOAD_FAILED", "下载源返回HTTP " + response.statusCode(), response.statusCode() >= 500);
                }
                copyLimited(body, temporary, ReleasePackageInspector.MAX_PACKAGE_BYTES);
            }
            return installArchive(temporary, "url:" + uri, expectedSha, activate);
        } catch (ApiException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "UPDATE_DOWNLOAD_FAILED", "下载失败: " + exception.getMessage(), true);
        } finally {
            deleteQuietly(temporary);
        }
    }

    private void copyLimited(InputStream input, Path destination, long maxBytes) {
        try {
            Files.createDirectories(destination.getParent());
            long total = 0;
            byte[] buffer = new byte[8192];
            try (OutputStream output = Files.newOutputStream(destination, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                int read;
                while ((read = input.read(buffer)) != -1) {
                    total += read;
                    if (total > maxBytes) {
                        throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "UPDATE_PACKAGE_TOO_LARGE", "更新包超过 " + maxBytes + " bytes上限");
                    }
                    output.write(buffer, 0, read);
                }
            }
            if (total == 0) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "PACKAGE_INVALID", "更新包为空");
            }
        } catch (ApiException exception) {
            deleteQuietly(destination);
            throw exception;
        } catch (IOException exception) {
            deleteQuietly(destination);
            throw new ApiException(HttpStatus.BAD_REQUEST, "UPDATE_READ_FAILED", "读取更新包失败: " + exception.getMessage());
        }
    }

    private Map<String, Object> installArchive(Path archive, String source, String expectedSha, boolean activate) {
        ensureDirectories();
        synchronized (lock) {
            String actualSha = inspector.digest(archive);
            String expected = normalizeShaOrThrow(expectedSha);
            if (expected != null && !expected.equals(actualSha)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "UPDATE_SHA256_MISMATCH", "更新包整体SHA-256不符，当前版本未改变");
            }
            ReleasePackage pkg = inspector.inspect(archive);
            if (!pkg.core()) {
                throw new ApiException(HttpStatus.NOT_IMPLEMENTED, "PLUGIN_UPDATE_PREWIRED_ONLY", "已识别更新包 kind=" + pkg.kind() + " id=" + pkg.id() + " version=" + pkg.version() + "；插件库更新规范已预埋，但安装将在后续版本启用");
            }
            if (!pkg.minUpdaterVersion().isBlank() && compareVersions(CoreVersion.VERSION, pkg.minUpdaterVersion()) < 0) {
                throw new ApiException(HttpStatus.CONFLICT, "UPDATER_TOO_OLD", "当前更新器 " + CoreVersion.VERSION + " 低于候选要求 " + pkg.minUpdaterVersion());
            }
            UpdateStateFile.State state = stateWithBaseline();
            if (state.active() == null) {
                throw new ApiException(HttpStatus.CONFLICT, "BASELINE_NOT_REGISTERED", "当前版本未由supervisor登记，无法建立回退基线；请使用发行包启动器启动");
            }
            if (pkg.version().equals(state.active().version()) && pkg.entryJarSha256().equalsIgnoreCase(state.active().sha256())) {
                throw new ApiException(HttpStatus.CONFLICT, "ALREADY_ACTIVE", "该版本已是活动版本: " + pkg.version());
            }
            Path versionDir = updateRoot.resolve("versions").resolve(pkg.version());
            Path targetJar = versionDir.resolve("aether-" + pkg.version() + ".jar");
            boolean existed = Files.isRegularFile(targetJar);
            if (existed && !inspector.digest(targetJar).equals(pkg.entryJarSha256())) {
                throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "已安装的 " + pkg.version() + " SHA-256不同，拒绝覆盖；请使用新版本号");
            }
            if (!existed) {
                inspector.copyJar(archive, pkg, targetJar);
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("version", pkg.version());
                metadata.put("kind", pkg.kind());
                metadata.put("id", pkg.id());
                metadata.put("title", pkg.title());
                metadata.put("sha256", pkg.entryJarSha256());
                metadata.put("bytes", pkg.entryJarBytes());
                metadata.put("archiveSha256", pkg.archiveSha256());
                metadata.put("legacy", pkg.legacy());
                metadata.put("source", source);
                metadata.put("installedAt", Instant.now().toString());
                try {
                    Files.writeString(versionDir.resolve("package-info.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(metadata), StandardCharsets.UTF_8);
                } catch (IOException exception) {
                    throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "UPDATE_STORAGE_FAILED", "写入候选元数据失败: " + exception.getMessage());
                }
            }
            try {
                preflight(pkg, targetJar);
            } catch (ApiException exception) {
                if (!existed) {
                    deleteRecursively(versionDir);
                }
                recordFailure(state, pkg, exception.getMessage());
                throw exception;
            }
            appendHistory(Map.of("type", "installed", "version", pkg.version(), "sha256", pkg.entryJarSha256(), "legacy", pkg.legacy(), "source", source));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", true);
            result.put("installed", true);
            result.put("activated", false);
            result.put("restartRequested", false);
            result.put("package", packageView(pkg));
            result.put("source", source);
            if (activate) {
                Map<String, Object> activated = activateInternal(pkg.version(), pkg.entryJarSha256(), null, true, true);
                result.putAll(activated);
                result.put("installed", true);
                result.put("package", packageView(pkg));
            }
            return result;
        }
    }

    public Map<String, Object> activate(String version, String expectedSha, Boolean autoRestart) {
        ensureDirectories();
        synchronized (lock) {
            return activateInternal(version, expectedSha, autoRestart, false, false);
        }
    }

    private Map<String, Object> activateInternal(String version, String expectedSha, Boolean autoRestart, boolean preflightAlreadyPassed, boolean nested) {
        if (!ReleasePackageInspector.isVersion(version)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UPDATE_VERSION_INVALID", "version格式不合法");
        }
        Path jar = updateRoot.resolve("versions").resolve(version).resolve("aether-" + version + ".jar");
        if (!Files.isRegularFile(jar)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CANDIDATE_NOT_FOUND", "没有已暂存的候选版本: " + version);
        }
        String actualSha = UpdateStateFile.sha256(jar);
        String expected = normalizeShaOrThrow(expectedSha);
        if (expected != null && !expected.equals(actualSha)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "UPDATE_SHA256_MISMATCH", "候选jar SHA-256不符，当前版本未改变");
        }
        UpdateStateFile.State state = stateWithBaseline();
        if (state.active() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "BASELINE_NOT_REGISTERED", "当前版本未由supervisor登记，无法安全回退");
        }
        UpdateStateFile.Entry candidate = new UpdateStateFile.Entry(version, jar.toString(), actualSha);
        if (same(candidate, state.active())) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_ACTIVE", "该版本已是活动版本: " + version);
        }
        if (!preflightAlreadyPassed) {
            ReleasePackage pkg = new ReleasePackage("", 0, false, ReleasePackageInspector.SCHEMA_VERSION, "core", "aether-evolve", version, "",
                    "", "", actualSha, sizeOf(jar), List.of(), "", "", "", 0);
            preflight(pkg, jar);
        }
        String direction = compareVersions(version, state.active().version()) > 0 ? "upgrade" : compareVersions(version, state.active().version()) < 0 ? "downgrade" : "reinstall";
        UpdateStateFile.Entry previous = state.active();
        UpdateStateFile.save(updateRoot, new UpdateStateFile.State(candidate, previous, null, null, Instant.now().toString()));
        appendHistory(Map.of("type", "activated", "mode", direction, "from", previous.version(), "to", version, "sha256", actualSha));
        boolean wantRestart = autoRestart == null || autoRestart;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("activated", true);
        result.put("mode", direction);
        result.put("fromVersion", previous.version());
        result.put("toVersion", version);
        result.put("active", entryView(candidate));
        result.put("previous", entryView(previous));
        result.put("supervisorMode", Boolean.getBoolean("aether.supervisor"));
        result.put("restartRequested", false);
        result.put("restartRequired", true);
        if (wantRestart && Boolean.getBoolean("aether.supervisor")) {
            result.put("restartRequested", true);
            result.put("restartRequired", false);
            log.info("update.restart.scheduled from={} to={} mode={}", previous.version(), version, direction);
            Thread.ofVirtual().name("aether-update-restart").start(() -> {
                try {
                    Thread.sleep(900);
                } catch (InterruptedException ignored) {
                }
                System.exit(AetherSupervisor.RESTART_EXIT_CODE);
            });
        }
        return result;
    }

    public Map<String, Object> rollback(Boolean autoRestart) {
        ensureDirectories();
        synchronized (lock) {
            UpdateStateFile.State state = stateWithBaseline();
            if (state.active() == null) {
                throw new ApiException(HttpStatus.CONFLICT, "BASELINE_NOT_REGISTERED", "当前版本未由supervisor登记");
            }
            if (!UpdateStateFile.valid(state.previous())) {
                throw new ApiException(HttpStatus.CONFLICT, "NO_PREVIOUS_VERSION", "当前没有可回退的上一版本");
            }
            UpdateStateFile.Entry previous = state.previous();
            Path previousJar = Path.of(previous.path()).toAbsolutePath().normalize();
            if (!UpdateStateFile.valid(previous)) {
                throw new ApiException(HttpStatus.CONFLICT, "PREVIOUS_ARTIFACT_INVALID", "上一版本jar已缺失或SHA-256不符，不能回退");
            }
            ReleasePackage pkg = new ReleasePackage("", 0, false, ReleasePackageInspector.SCHEMA_VERSION, "core", "aether-evolve", previous.version(), "",
                    "", "", previous.sha256(), sizeOf(previousJar), List.of(), "", "", "", 0);
            preflight(pkg, previousJar);
            UpdateStateFile.Entry current = state.active();
            UpdateStateFile.save(updateRoot, new UpdateStateFile.State(previous, current, null, null, Instant.now().toString()));
            appendHistory(Map.of("type", "activated", "mode", "rollback", "from", current.version(), "to", previous.version(), "sha256", previous.sha256()));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", true);
            result.put("activated", true);
            result.put("mode", "rollback");
            result.put("fromVersion", current.version());
            result.put("toVersion", previous.version());
            result.put("active", entryView(previous));
            result.put("previous", entryView(current));
            result.put("supervisorMode", Boolean.getBoolean("aether.supervisor"));
            result.put("restartRequested", false);
            result.put("restartRequired", true);
            if (autoRestart == null || autoRestart) {
                if (Boolean.getBoolean("aether.supervisor")) {
                    result.put("restartRequested", true);
                    result.put("restartRequired", false);
                    Thread.ofVirtual().name("aether-update-restart").start(() -> {
                        try {
                            Thread.sleep(900);
                        } catch (InterruptedException ignored) {
                        }
                        System.exit(AetherSupervisor.RESTART_EXIT_CODE);
                    });
                }
            }
            return result;
        }
    }

    private void preflight(ReleasePackage pkg, Path candidateJar) {
        String id = "preflight-" + UUID.randomUUID();
        Path base = updateRoot.resolve("preflight");
        Path work = base.resolve(id + "-work");
        Path log = base.resolve(id + ".log");
        Process process = null;
        try {
            Files.createDirectories(work);
            int port;
            try (ServerSocket socket = new ServerSocket(0)) {
                port = socket.getLocalPort();
            }
            String executable = Path.of(System.getProperty("java.home"), "bin", isWindows() ? "java.exe" : "java").toString();
            ProcessBuilder builder = new ProcessBuilder(executable, "-jar", candidateJar.toString(), "--server.address=127.0.0.1",
                    "--server.port=" + port, "--aether.work-root=" + work.toAbsolutePath());
            builder.redirectErrorStream(true);
            builder.redirectOutput(log.toFile());
            process = builder.start();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
            long deadline = System.nanoTime() + Duration.ofSeconds(preflightTimeoutSeconds).toNanos();
            String last = "等待候选进程启动";
            while (System.nanoTime() < deadline) {
                if (!process.isAlive()) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PREFLIGHT_FAILED", "候选版本启动前退出 code=" + process.exitValue() + "；日志 " + log);
                }
                try {
                    HttpResponse<String> health = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/health"))
                            .timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString());
                    if (health.statusCode() == 200) {
                        HttpResponse<String> version = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/version"))
                                .timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString());
                        if (version.statusCode() == 200 && version.body().contains("\"coreVersion\":\"" + pkg.version() + "\"")) {
                            Thread.sleep(500);
                            if (!process.isAlive()) {
                                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PREFLIGHT_FAILED", "候选版本预验存活检查失败；日志 " + log);
                            }
                            appendHistory(Map.of("type", "preflight-passed", "version", pkg.version(), "sha256", pkg.entryJarSha256()));
                            return;
                        }
                        last = "版本不符: " + version.body();
                    } else {
                        last = "health HTTP " + health.statusCode();
                    }
                } catch (ApiException exception) {
                    throw exception;
                } catch (Exception exception) {
                    last = exception.getClass().getSimpleName();
                }
                Thread.sleep(300);
            }
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PREFLIGHT_FAILED", "候选版本预验超时（" + preflightTimeoutSeconds + "s, " + last + "）；日志 " + log);
        } catch (ApiException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PREFLIGHT_FAILED", "候选版本预验异常: " + exception.getMessage() + "；日志 " + log);
        } finally {
            if (process != null) {
                try {
                    process.descendants().forEach(ProcessHandle::destroy);
                    process.destroy();
                    if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                        process.descendants().forEach(ProcessHandle::destroyForcibly);
                        process.destroyForcibly();
                        process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS);
                    }
                } catch (Exception ignored) {
                }
            }
            deleteRecursively(work);
        }
    }

    private void recordFailure(UpdateStateFile.State state, ReleasePackage pkg, String message) {
        UpdateStateFile.Entry failed = new UpdateStateFile.Entry(pkg.version(), updateRoot.resolve("versions").resolve(pkg.version()).resolve("aether-" + pkg.version() + ".jar").toString(), pkg.entryJarSha256());
        UpdateStateFile.save(updateRoot, new UpdateStateFile.State(state.active(), state.previous(), failed, message, Instant.now().toString()));
        appendHistory(Map.of("type", "preflight-failed", "version", pkg.version(), "message", message == null ? "" : message));
    }

    private Map<String, Object> packageView(ReleasePackage pkg) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("legacy", pkg.legacy());
        map.put("schemaVersion", pkg.schemaVersion());
        map.put("kind", pkg.kind());
        map.put("id", pkg.id());
        map.put("version", pkg.version());
        map.put("title", pkg.title());
        map.put("entryJarPath", pkg.entryJarPath());
        map.put("entryJarSha256", pkg.entryJarSha256());
        map.put("entryJarBytes", pkg.entryJarBytes());
        map.put("archiveSha256", pkg.archiveSha256());
        map.put("archiveBytes", pkg.archiveBytes());
        map.put("sourceTag", pkg.sourceTag());
        map.put("sourceCommit", pkg.sourceCommit());
        map.put("declaredPlugins", pkg.declaredPlugins());
        map.put("artifacts", pkg.artifacts());
        return map;
    }

    private void appendHistory(Map<String, Object> event) {
        try {
            ensureDirectories();
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("at", Instant.now().toString());
            record.putAll(event);
            Files.writeString(updateRoot.resolve("history.jsonl"), mapper.writeValueAsString(record) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception exception) {
            log.warn("update.history.failed reason={}", exception.toString());
        }
    }

    private List<Map<String, Object>> recentHistory(int limit) {
        Path file = updateRoot.resolve("history.jsonl");
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            List<Map<String, Object>> result = new ArrayList<>();
            for (int index = Math.max(0, lines.size() - limit); index < lines.size(); index++) {
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> parsed = mapper.readValue(lines.get(index), Map.class);
                    result.add(parsed);
                } catch (Exception ignored) {
                }
            }
            return result;
        } catch (Exception exception) {
            return List.of();
        }
    }

    public static int compareVersions(String left, String right) {
        String[] a = left.split("\\.");
        String[] b = right.split("\\.");
        for (int index = 0; index < 4; index++) {
            int compared = Integer.compare(Integer.parseInt(a[index]), Integer.parseInt(b[index]));
            if (compared != 0) {
                return compared;
            }
        }
        return 0;
    }

    private static String normalizeShaOrThrow(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (!value.matches("[0-9a-f]{64}")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UPDATE_SHA256_INVALID", "sha256必须是64位十六进制");
        }
        return value;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static long sizeOf(Path path) {
        try {
            return Files.size(path);
        } catch (IOException exception) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "UPDATE_STORAGE_FAILED", "读取候选文件大小失败: " + exception.getMessage());
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (Exception ignored) {
        }
    }

    private static void deleteRecursively(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try (var stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(UpdateManager::deleteQuietly);
        } catch (Exception ignored) {
        }
    }
}
