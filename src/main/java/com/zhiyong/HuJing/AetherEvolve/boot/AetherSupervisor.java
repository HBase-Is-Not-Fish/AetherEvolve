package com.zhiyong.HuJing.AetherEvolve.boot;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tiny zero-dependency boot supervisor. It selects the active versioned jar, starts it as a child JVM,
 * waits for real HTTP health/version confirmation and atomically falls back before relaunching when startup fails.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-27
 */
public final class AetherSupervisor {
    public static final String VERSION = "0.0.3.0";
    public static final int RESTART_EXIT_CODE = 75;
    private static final Pattern JAR_VERSION = Pattern.compile("aether-([0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+)\\.jar");

    private AetherSupervisor() {
    }

    private static final class StartupFailure extends Exception {
        private final String reason;

        private StartupFailure(String reason) {
            super(reason);
            this.reason = reason;
        }

        private String reason() {
            return reason;
        }
    }

    public static void main(String[] args) {
        Path updateRoot = updateRoot(args);
        Path bundled = bundledJar();
        int port = port(args);
        long timeoutSeconds = longSetting("aether.update.boot-timeout-seconds", args, 60);
        long graceMillis = longSetting("aether.update.boot-grace-ms", args, 1200);
        log("starting bootstrap=" + VERSION + " updateRoot=" + updateRoot + " bundled=" + bundled + " port=" + port + " timeoutSeconds=" + timeoutSeconds);
        try {
            Files.createDirectories(updateRoot);
            if (!Files.isRegularFile(bundled)) {
                log("bundled jar not found: " + bundled);
                System.exit(2);
                return;
            }
            UpdateStateFile.Entry bundledEntry = new UpdateStateFile.Entry(versionOf(bundled), bundled.toAbsolutePath().toString(), UpdateStateFile.sha256(bundled));
            while (true) {
                UpdateStateFile.State state = UpdateStateFile.load(updateRoot);
                UpdateStateFile.Entry target = UpdateStateFile.valid(state.active()) ? state.active() : bundledEntry;
                if (!UpdateStateFile.valid(state.active())) {
                    UpdateStateFile.Entry previous = UpdateStateFile.valid(state.previous()) && !sameArtifact(state.previous(), target) ? state.previous() : null;
                    state = new UpdateStateFile.State(target, previous, state.lastFailed(), state.lastFailedReason(), Instant.now().toString());
                    UpdateStateFile.save(updateRoot, state);
                }
                UpdateStateFile.Entry fallback = fallback(state, target, bundledEntry);
                Process child = null;
                try {
                    log("launch version=" + target.version() + " jar=" + target.path());
                    child = launch(target, bundled, updateRoot, args);
                    String failure = awaitReady(child, port, target.version(), timeoutSeconds, graceMillis);
                    if (failure != null) {
                        throw new StartupFailure(failure);
                    }
                    log("healthy version=" + target.version() + " pid=" + child.pid());
                    int code = child.waitFor();
                    if (code == RESTART_EXIT_CODE) {
                        log("restart requested by application (exit 75)");
                        continue;
                    }
                    log("child exited code=" + code);
                    System.exit(code);
                    return;
                } catch (StartupFailure startupFailure) {
                    terminate(child);
                    UpdateStateFile.State current = UpdateStateFile.load(updateRoot);
                    if (fallback != null && !sameArtifact(fallback, target) && UpdateStateFile.valid(fallback)) {
                        log("startup failed for " + target.version() + ": " + startupFailure.reason() + "; automatic rollback -> " + fallback.version());
                        UpdateStateFile.save(updateRoot, new UpdateStateFile.State(fallback, null, target, startupFailure.reason(), Instant.now().toString()));
                        continue;
                    }
                    log("startup failed for " + target.version() + ": " + startupFailure.reason() + "; no valid fallback, exit 1");
                    UpdateStateFile.Entry active = UpdateStateFile.valid(current.active()) ? current.active() : target;
                    UpdateStateFile.save(updateRoot, new UpdateStateFile.State(active, current.previous(), target, startupFailure.reason(), Instant.now().toString()));
                    System.exit(1);
                    return;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    terminate(child);
                    System.exit(130);
                    return;
                }
            }
        } catch (Exception exception) {
            log("fatal: " + exception);
            System.exit(1);
        }
    }

    private static UpdateStateFile.Entry fallback(UpdateStateFile.State state, UpdateStateFile.Entry target, UpdateStateFile.Entry bundled) {
        if (UpdateStateFile.valid(state.previous()) && !sameArtifact(state.previous(), target)) {
            return state.previous();
        }
        if (!sameArtifact(bundled, target)) {
            return bundled;
        }
        return null;
    }

    private static boolean sameArtifact(UpdateStateFile.Entry left, UpdateStateFile.Entry right) {
        if (left == null || right == null) {
            return false;
        }
        return left.version().equals(right.version()) && left.sha256().equalsIgnoreCase(right.sha256());
    }

    private static Process launch(UpdateStateFile.Entry target, Path bundled, Path updateRoot, String[] args) throws IOException {
        String executable = Path.of(System.getProperty("java.home"), "bin", isWindows() ? "java.exe" : "java").toString();
        List<String> command = new ArrayList<>();
        command.add(executable);
        command.add("-Daether.supervisor=true");
        command.add("-Daether.update.root=" + updateRoot.toAbsolutePath());
        command.add("-Daether.bundled.jar=" + bundled.toAbsolutePath());
        command.add("-jar");
        command.add(target.path());
        command.addAll(Arrays.asList(args));
        return new ProcessBuilder(command).inheritIO().start();
    }

    private static String awaitReady(Process child, int port, String expectedVersion, long timeoutSeconds, long graceMillis) throws InterruptedException {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).followRedirects(HttpClient.Redirect.NEVER).build();
        long deadline = System.nanoTime() + Duration.ofSeconds(timeoutSeconds).toNanos();
        String last = "no HTTP response yet";
        while (System.nanoTime() < deadline) {
            if (!child.isAlive()) {
                return "child exited early with code " + child.exitValue();
            }
            try {
                HttpResponse<String> health = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/health"))
                        .timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString());
                if (health.statusCode() == 200) {
                    HttpResponse<String> version = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/version"))
                            .timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString());
                    if (version.statusCode() == 200 && version.body().contains("\"coreVersion\":\"" + expectedVersion + "\"")) {
                        Thread.sleep(Math.max(0, graceMillis));
                        if (!child.isAlive()) {
                            return "child exited during boot grace period with code " + child.exitValue();
                        }
                        return null;
                    }
                    last = "version mismatch: expected " + expectedVersion + " got " + version.body();
                } else {
                    last = "health HTTP " + health.statusCode();
                }
            } catch (IOException exception) {
                last = exception.getClass().getSimpleName() + ": " + exception.getMessage();
            } catch (InterruptedException interrupted) {
                throw interrupted;
            }
            Thread.sleep(300);
        }
        return "boot timeout after " + timeoutSeconds + "s (" + last + ")";
    }

    private static void terminate(Process child) {
        if (child == null) {
            return;
        }
        try {
            child.descendants().forEach(ProcessHandle::destroy);
            child.destroy();
            if (!child.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                child.descendants().forEach(ProcessHandle::destroyForcibly);
                child.destroyForcibly();
                child.waitFor(2, java.util.concurrent.TimeUnit.SECONDS);
            }
        } catch (Exception ignored) {
        }
    }

    private static Path bundledJar() {
        String value = System.getProperty("aether.bundled.jar");
        if (value == null || value.isBlank()) {
            String home = System.getProperty("aether.app.home", System.getProperty("user.dir"));
            value = Path.of(home, "lib", "aether-" + VERSION + ".jar").toString();
        }
        return Path.of(value).toAbsolutePath().normalize();
    }

    private static Path updateRoot(String[] args) {
        String configured = System.getProperty("aether.update.root");
        if (configured == null || configured.isBlank()) {
            configured = arg(args, "--aether.update.root");
        }
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured).toAbsolutePath().normalize();
        }
        String workRoot = arg(args, "--aether.work-root");
        Path root = workRoot == null || workRoot.isBlank() ? Path.of(System.getProperty("user.dir")) : Path.of(workRoot);
        return root.toAbsolutePath().normalize().resolve(".aether/updates");
    }

    private static int port(String[] args) {
        String parsed = arg(args, "--server.port");
        try {
            return Integer.parseInt(parsed == null || parsed.isBlank() ? "8080" : parsed);
        } catch (NumberFormatException exception) {
            return 8080;
        }
    }

    private static long longSetting(String key, String[] args, long defaultValue) {
        String value = System.getProperty(key);
        if (value == null || value.isBlank()) {
            value = arg(args, "--" + key);
        }
        try {
            return value == null || value.isBlank() ? defaultValue : Long.parseLong(value);
        } catch (NumberFormatException exception) {
            return defaultValue;
        }
    }

    private static String arg(String[] args, String name) {
        for (int index = 0; index < args.length; index++) {
            String item = args[index];
            if (item.startsWith(name + "=")) {
                return item.substring(name.length() + 1);
            }
            if (item.equals(name) && index + 1 < args.length) {
                return args[index + 1];
            }
        }
        return null;
    }

    private static String versionOf(Path jar) {
        Matcher matcher = JAR_VERSION.matcher(jar.getFileName().toString());
        return matcher.find() ? matcher.group(1) : VERSION;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static void log(String message) {
        System.out.println("[aether-supervisor] " + message);
        System.out.flush();
    }
}
