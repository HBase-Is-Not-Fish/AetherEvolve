package com.zhiyong.HuJing.AetherEvolve;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AetherEvolveIntegrationTest {

    private static final Path WORK_ROOT = createWorkRoot();
    private static final String DEFAULT_USERNAME = "AetherEvolve";
    private static final String DEFAULT_PASSWORD = "123456";
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @Value("${local.server.port}")
    private int port;
    private String token;

    private static Path createWorkRoot() {
        try {
            return Files.createTempDirectory("aether-integration-").toAbsolutePath().normalize();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @DynamicPropertySource
    static void registerWorkRoot(DynamicPropertyRegistry registry) {
        registry.add("aether.work-root", () -> WORK_ROOT.toString());
    }

    @AfterAll
    static void deleteWorkRoot() throws IOException {
        try (var paths = Files.walk(WORK_ROOT)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // The live Spring SQLite connection can hold WAL files on Windows until context shutdown.
                }
            });
        }
    }

    @BeforeEach
    void login() throws Exception {
        HttpResponse<String> response = request(HttpRequest.newBuilder(uri("/api/v1/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(loginBody(DEFAULT_USERNAME, DEFAULT_PASSWORD))));
        assertEquals(200, response.statusCode());
        token = extract(response.body(), "accessToken");
        assertFalse(token.isBlank());
    }

    @Test
    void publicHealthAndVersionExposeTheRunningNode() throws Exception {
        HttpResponse<String> health = request(HttpRequest.newBuilder(uri("/api/v1/health")).GET());
        assertEquals(200, health.statusCode());
        assertTrue(health.body().contains("\"ok\":true"));
        assertTrue(health.body().contains("\"status\":\"UP\""));
        assertTrue(health.body().contains("\"workRoot\":\"" + jsonEscaped(WORK_ROOT.toString()) + "\""));
        assertTrue(health.body().contains("\"startedAt\":\""));
        assertTrue(health.body().contains("\"serverBootAt\":\""));
        assertTrue(health.body().contains("\"uptimeMs\":"));
        assertTrue(health.body().contains("\"serverUptimeMs\":"));
        assertFalse(health.body().contains("\"serverUptimeMs\":null"));

        HttpResponse<String> version = request(HttpRequest.newBuilder(uri("/api/v1/version")).GET());
        assertEquals(200, version.statusCode());
        assertTrue(version.body().contains("\"name\":\"AetherEvolve\""));
        assertTrue(version.body().contains("\"coreVersion\":\"" + CoreVersion.VERSION + "\""));
    }

    @Test
    void protectedApiRejectsMissingOrInvalidBearerAndLoginRejectsWrongPassword() throws Exception {
        assertEquals(401, request(HttpRequest.newBuilder(uri("/api/v1/files?path=missing.txt")).GET()).statusCode());
        assertEquals(401, request(HttpRequest.newBuilder(uri("/api/v1/auth/codes")).header("Authorization", "Bearer wrong").GET()).statusCode());
        HttpResponse<String> wrongLogin = request(HttpRequest.newBuilder(uri("/api/v1/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(loginBody(DEFAULT_USERNAME, "wrong"))));
        assertEquals(401, wrongLogin.statusCode());
        assertTrue(wrongLogin.body().contains("INVALID_CREDENTIALS"));
        assertTrue(request(HttpRequest.newBuilder(uri("/api/v1/auth/codes")).header("Authorization", bearer()).GET()).body().contains("*"));
    }

    @Test
    void uploadDownloadRoundTripAndChecksumRejectionPreservesOldFile() throws Exception {
        String relative = "junit/round-trip.txt";
        byte[] content = "hello aether 太衍\n".getBytes(StandardCharsets.UTF_8);
        String sha = sha256(content);
        HttpResponse<String> upload = putFile(relative, content, sha, content.length);
        assertEquals(200, upload.statusCode());
        assertTrue(upload.body().contains("\"bytes\":20"));
        assertTrue(upload.body().contains("\"sha256\":\"" + sha + "\""));
        assertTrue(Files.readString(WORK_ROOT.resolve(relative)).contains("太衍"));

        HttpResponse<byte[]> download = requestBytes(HttpRequest.newBuilder(uri("/api/v1/files?path=" + relative))
                .header("Authorization", bearer()).GET());
        assertEquals(200, download.statusCode());
        assertArrayEquals(content, download.body());
        assertEquals(sha, download.headers().firstValue("X-Aether-SHA256").orElseThrow());

        byte[] changed = "changed content".getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> bad = putFile(relative, changed, "0".repeat(64), changed.length);
        assertEquals(422, bad.statusCode());
        assertTrue(bad.body().contains("CHECKSUM_MISMATCH"));
        assertArrayEquals(content, Files.readAllBytes(WORK_ROOT.resolve(relative)));

        HttpResponse<String> wrongSize = putFile(relative, changed, sha256(changed), changed.length + 1);
        assertEquals(422, wrongSize.statusCode());
        assertTrue(wrongSize.body().contains("SIZE_MISMATCH"));
        assertArrayEquals(content, Files.readAllBytes(WORK_ROOT.resolve(relative)));

        HttpResponse<String> duplicate = putFile(relative, content, sha, content.length);
        assertEquals(200, duplicate.statusCode());
        assertTrue(duplicate.body().contains("\"replaced\":false"));
    }

    @Test
    void execReturnsRealOutputExitCodeLogsAndIdempotentReplay() throws Exception {
        String script = isWindows()
                ? "Write-Output 'hello-aether'; [Console]::Error.WriteLine('err-aether'); cmd /c exit 7; exit $LASTEXITCODE"
                : "echo hello-aether; echo err-aether >&2; exit 7";
        String key = "junit-exec-normal";
        HttpResponse<String> first = execute(key, script, 5000);
        assertEquals(200, first.statusCode());
        assertTrue(first.body().contains("\"status\":\"completed\""));
        assertTrue(first.body().contains("\"exitCode\":7"));
        assertTrue(first.body().contains("\"stdout\":\"hello-aether"));
        assertTrue(first.body().contains("\"stderr\":\"err-aether"));
        assertTrue(first.body().contains("\"timedOut\":false"));
        String operationId = extract(first.body(), "operationId");
        Path stdoutLog = WORK_ROOT.resolve(".aether/logs/operations/" + operationId + ".stdout.log");
        Path stderrLog = WORK_ROOT.resolve(".aether/logs/operations/" + operationId + ".stderr.log");
        assertTrue(Files.readString(stdoutLog).contains("hello-aether"));
        assertTrue(Files.readString(stderrLog).contains("err-aether"));

        HttpResponse<String> replay = execute(key, script, 5000);
        assertEquals(first.body(), replay.body());

        HttpResponse<String> conflict = execute(key, script + " ", 5000);
        assertEquals(409, conflict.statusCode());
        assertTrue(conflict.body().contains("IDEMPOTENCY_CONFLICT"));
    }

    @Test
    void execTimeoutKillsAndReportsNoFakeOutput() throws Exception {
        String script = isWindows() ? "Start-Sleep -Seconds 3; Write-Output 'should-not-finish'" : "sleep 3; echo should-not-finish";
        HttpResponse<String> response = execute("junit-exec-timeout", script, 500);
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"status\":\"timed_out\""));
        assertTrue(response.body().contains("\"timedOut\":true"));
        assertTrue(response.body().contains("\"killed\":true"));
        assertTrue(response.body().contains("\"exitCode\":null"));
        assertFalse(response.body().contains("should-not-finish"));
    }

    private HttpResponse<String> putFile(String relative, byte[] bytes, String sha, long declaredSize) throws Exception {
        return request(HttpRequest.newBuilder(uri("/api/v1/files?path=" + relative))
                .header("Authorization", bearer())
                .header("X-Aether-SHA256", sha)
                .header("X-Aether-Size", Long.toString(declaredSize))
                .header("Idempotency-Key", "junit-upload")
                .header("Content-Type", "application/octet-stream")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)));
    }

    private HttpResponse<String> execute(String key, String script, long timeoutMs) throws Exception {
        String body = "{\"script\":\"" + jsonEscaped(script) + "\",\"workdir\":\".\",\"timeoutMs\":" + timeoutMs + "}";
        return request(HttpRequest.newBuilder(uri("/api/v1/exec"))
                .header("Authorization", bearer())
                .header("Idempotency-Key", key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    private HttpResponse<String> request(HttpRequest.Builder builder) throws Exception {
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<byte[]> requestBytes(HttpRequest.Builder builder) throws Exception {
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private String bearer() {
        return "Bearer " + token;
    }

    private static String loginBody(String username, String password) {
        return "{\"username\":\"" + jsonEscaped(username) + "\",\"password\":\"" + jsonEscaped(password) + "\"}";
    }

    private static String jsonEscaped(String value) {
        StringBuilder out = new StringBuilder();
        for (char ch : value.toCharArray()) {
            switch (ch) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(ch);
            }
        }
        return out.toString();
    }

    private static String extract(String text, String field) {
        Matcher matcher = Pattern.compile("\"" + field + "\":\"([^\"]+)\"").matcher(text);
        assertTrue(matcher.find(), "missing field " + field);
        return matcher.group(1);
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }
}
