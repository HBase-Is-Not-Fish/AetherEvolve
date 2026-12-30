package com.zhiyong.HuJing.AetherEvolve.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.example.fixture.dual.DualConflictPlugin;
import com.example.fixture.echo.EchoPlugin;
import com.example.fixture.model.ModelOnlyPlugin;
import com.example.fixture.other.OtherPlugin;
import com.example.fixture.pricing.PricingOnlyPlugin;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelUsage;
import com.zhiyong.HuJing.AetherEvolve.pricing.PricingOutcome;
import com.zhiyong.HuJing.AetherEvolve.pricing.PricingService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PluginHostIntegrationTest {
    private static final Path WORK_ROOT = createWorkRoot();
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @Value("${local.server.port}")
    private int port;
    @Autowired
    private PricingService pricing;
    private String token;

    private static Path createWorkRoot() {
        try {
            return Files.createTempDirectory("aether-plugin-integration-").toAbsolutePath().normalize();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @DynamicPropertySource
    static void register(DynamicPropertyRegistry registry) {
        registry.add("aether.work-root", () -> WORK_ROOT.toString());
    }

    @AfterAll
    static void cleanup() {
        try (Stream<Path> stream = Files.walk(WORK_ROOT)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    @BeforeEach
    void login() throws Exception {
        HttpResponse<String> response = send("POST", "/api/v1/auth/login", "{\"username\":\"AetherEvolve\",\"password\":\"123456\"}", Map.of());
        assertEquals(200, response.statusCode());
        token = json(response.body()).path("accessToken").asText();
        assertFalse(token.isBlank());
        resetPlugins();
    }

    private void resetPlugins() throws Exception {
        for (JsonNode plugin : get("/api/v1/plugins").path("plugins")) {
            if (!plugin.path("activeVersion").isNull()) {
                assertEquals(200, disable(plugin.path("id").asText()).statusCode());
            }
        }
        Path plugins = WORK_ROOT.resolve("plugins");
        if (Files.exists(plugins)) {
            try (Stream<Path> stream = Files.walk(plugins)) {
                stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                    }
                });
            }
        }
        Files.deleteIfExists(WORK_ROOT.resolve(".aether/plugins/state.json"));
        refresh();
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> send(String method, String path, String body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path)).header("Authorization", "Bearer " + token);
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        headers.forEach(builder::header);
        if ("GET".equals(method)) {
            builder.GET();
        } else if ("DELETE".equals(method)) {
            builder.method("DELETE", HttpRequest.BodyPublishers.noBody());
        } else {
            builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode json(String value) {
        return MAPPER.readTree(value);
    }

    private JsonNode get(String path) throws Exception {
        HttpResponse<String> response = send("GET", path, null, Map.of());
        assertEquals(200, response.statusCode(), response.body());
        return json(response.body());
    }

    private HttpResponse<String> post(String path, Object body) throws Exception {
        return send("POST", path, body == null ? null : MAPPER.writeValueAsString(body), Map.of());
    }

    private HttpResponse<String> postWithHeader(String path, Object body, String header, String value) throws Exception {
        return send("POST", path, MAPPER.writeValueAsString(body), Map.of(header, value));
    }

    private void refresh() throws Exception {
        HttpResponse<String> response = post("/api/v1/plugins/refresh", null);
        assertEquals(200, response.statusCode(), response.body());
    }

    private HttpResponse<String> enable(String id, String version, Map<String, Object> config) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        if (config != null) {
            body.put("config", config);
        }
        return post("/api/v1/plugins/" + id + "/versions/" + version + "/enable", body);
    }

    private HttpResponse<String> disable(String id) throws Exception {
        return post("/api/v1/plugins/" + id + "/disable", null);
    }

    private JsonNode invoke(String name, Map<String, Object> arguments, Long timeoutMs, String idempotencyKey) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("arguments", arguments);
        if (timeoutMs != null) {
            body.put("timeoutMs", timeoutMs);
        }
        HttpResponse<String> response = idempotencyKey == null
                ? post("/api/v1/tools/" + name + "/invoke", body)
                : postWithHeader("/api/v1/tools/" + name + "/invoke", body, "Idempotency-Key", idempotencyKey);
        assertEquals(200, response.statusCode(), response.body());
        return json(response.body());
    }

    private JsonNode findTool(String name) throws Exception {
        for (JsonNode tool : get("/api/v1/tools").path("tools")) {
            if (name.equals(tool.path("name").asText())) {
                return tool;
            }
        }
        return null;
    }

    private JsonNode findPlugin(String responseBody, String id) {
        for (JsonNode plugin : json(responseBody).path("plugins")) {
            if (id.equals(plugin.path("id").asText())) {
                return plugin;
            }
        }
        return null;
    }

    @Test
    @Order(1)
    void baselineBuiltinToolsWorkWithoutPlugins() throws Exception {
        JsonNode tools = get("/api/v1/tools").path("tools");
        List<String> names = new ArrayList<>();
        for (JsonNode tool : tools) {
            names.add(tool.path("name").asText());
            if (List.of("system-info", "file-read", "file-write", "command").contains(tool.path("name").asText())) {
                assertEquals("core", tool.path("owner").asText());
                assertTrue(tool.path("builtin").asBoolean());
            }
        }
        assertTrue(names.containsAll(List.of("system-info", "file-read", "file-write", "command")));

        JsonNode info = invoke("system-info", Map.of(), null, null);
        assertEquals("succeeded", info.path("status").asText());
        assertTrue(info.path("ok").asBoolean());
        assertFalse(info.path("output").path("os").asText().isBlank());

        String content = "hello tool 太衍";
        Map<String, Object> writeArgs = new LinkedHashMap<>();
        writeArgs.put("path", "plugin-junit/written.txt");
        writeArgs.put("content", content);
        JsonNode written = invoke("file-write", writeArgs, null, "junit-write-1");
        assertEquals("succeeded", written.path("status").asText());
        assertEquals(content, Files.readString(WORK_ROOT.resolve("plugin-junit/written.txt"), StandardCharsets.UTF_8));
        JsonNode read = invoke("file-read", Map.of("path", "plugin-junit/written.txt"), null, null);
        assertEquals(content, read.path("output").path("text").asText());

        String script = System.getProperty("os.name").toLowerCase().contains("win")
                ? "Write-Output 'tool-host'" : "echo tool-host";
        JsonNode command = invoke("command", Map.of("script", script), null, "junit-command-1");
        assertEquals("succeeded", command.path("status").asText());
        assertEquals(0, command.path("output").path("exitCode").asInt());
        assertTrue(command.path("output").path("stdout").asText().contains("tool-host"));
    }

    @Test
    void validationDoesNotAutoEnableAndRejectsIncompatibleManifest() throws Exception {
        String id = "com.example.validation";
        PluginFixtureInstaller.install(WORK_ROOT, id, "1.0.0", EchoPlugin.class, PluginFixtureInstaller.echoSchema(), List.of(), List.of());
        refresh();
        assertTrue(findTool("fixture.echo") == null);
        JsonNode plugin = findPlugin(post("/api/v1/plugins/refresh", null).body(), id);
        assertNotNull(plugin);
        assertEquals("validated", plugin.path("versions").get(0).path("state").asText());
        assertTrue(plugin.path("versions").get(0).path("valid").asBoolean());

        String bad = "{\"manifestVersion\":1,\"id\":\"com.example.incompatible\",\"name\":\"Bad\",\"version\":\"1.0.0\",\"apiVersion\":\"0.1\",\"coreRange\":\">=9.0.0\",\"entrypoints\":{\"java\":{\"kind\":\"in-process\",\"mainClass\":\"com.example.fixture.echo.EchoPlugin\"}},\"slots\":[\"ToolProvider\"],\"configSchema\":{\"type\":\"object\"},\"license\":\"Apache-2.0\"}";
        PluginFixtureInstaller.installRaw(WORK_ROOT, "com.example.incompatible", "1.0.0", bad, null);
        refresh();
        HttpResponse<String> denied = enable("com.example.incompatible", "1.0.0", null);
        assertEquals(400, denied.statusCode());
        assertTrue(denied.body().contains("PLUGIN_NOT_VALID"));
        assertTrue(denied.body().contains("coreRange"));
    }

    @Test
    void enableInvokeHotConfigAndToolCallRecord() throws Exception {
        String id = "com.example.echo.live";
        PluginFixtureInstaller.install(WORK_ROOT, id, "1.0.0", EchoPlugin.class, PluginFixtureInstaller.echoSchema(), List.of(), List.of());
        refresh();
        HttpResponse<String> enabled = enable(id, "1.0.0", Map.of("prefix", "[v1]"));
        assertEquals(200, enabled.statusCode(), enabled.body());
        JsonNode tool = findTool("fixture.echo");
        assertNotNull(tool);
        assertEquals(id, tool.path("owner").asText());
        assertEquals("1.0.0", tool.path("providerVersion").asText());

        JsonNode result = invoke("fixture.echo", Map.of("message", "hello"), null, null);
        assertEquals("succeeded", result.path("status").asText());
        assertTrue(result.path("ok").asBoolean());
        assertEquals("1.0.0", result.path("output").path("version").asText());
        assertEquals("[v1]hello", result.path("output").path("message").asText());
        String callId = result.path("toolCallId").asText();
        JsonNode stored = get("/api/v1/tool-calls/" + callId);
        assertEquals("succeeded", stored.path("status").asText());
        assertEquals(id, stored.path("owner").asText());
        assertTrue(Files.isRegularFile(WORK_ROOT.resolve(".aether/tool-calls/" + callId + ".json")));

        HttpResponse<String> hot = enable(id, "1.0.0", Map.of("prefix", "[hot]"));
        assertEquals(200, hot.statusCode(), hot.body());
        JsonNode after = invoke("fixture.echo", Map.of("message", "hello"), null, null);
        assertEquals("[hot]hello", after.path("output").path("message").asText());

        HttpResponse<String> badConfig = enable(id, "1.0.0", Map.of("prefix", 42));
        assertEquals(400, badConfig.statusCode());
        assertTrue(badConfig.body().contains("INVALID_CONFIG"));
        JsonNode still = invoke("fixture.echo", Map.of("message", "hello"), null, null);
        assertEquals("[hot]hello", still.path("output").path("message").asText());
    }

    @Test
    void hotUpgradeSwitchesVersionAndBadCandidateKeepsOldActive() throws Exception {
        String id = "com.example.upgrade";
        PluginFixtureInstaller.install(WORK_ROOT, id, "1.0.0", EchoPlugin.class, PluginFixtureInstaller.echoSchema(), List.of(), List.of());
        PluginFixtureInstaller.install(WORK_ROOT, id, "2.0.0", EchoPlugin.class, PluginFixtureInstaller.echoSchema(), List.of(), List.of());
        PluginFixtureInstaller.install(WORK_ROOT, id, "3.0.0", EchoPlugin.class, PluginFixtureInstaller.echoSchema(), List.of(), List.of());
        refresh();
        assertEquals(200, enable(id, "1.0.0", Map.of("prefix", "[u]")).statusCode());
        assertEquals("1.0.0", invoke("fixture.echo", Map.of("message", "x"), null, null).path("output").path("version").asText());
        HttpResponse<String> bad = enable(id, "3.0.0", Map.of("prefix", "[u]", "mode", "fail-start"));
        assertEquals(400, bad.statusCode(), bad.body());
        assertTrue(bad.body().contains("PLUGIN_START_FAILED"));
        JsonNode oldStill = invoke("fixture.echo", Map.of("message", "x"), null, null);
        assertEquals("1.0.0", oldStill.path("output").path("version").asText());
        assertEquals("[u]x", oldStill.path("output").path("message").asText());

        HttpResponse<String> upgraded = enable(id, "2.0.0", null);
        assertEquals(200, upgraded.statusCode(), upgraded.body());
        JsonNode newer = invoke("fixture.echo", Map.of("message", "x"), null, null);
        assertEquals("2.0.0", newer.path("output").path("version").asText());
        assertEquals("[u]x", newer.path("output").path("message").asText());

        HttpResponse<String> downgraded = enable(id, "1.0.0", null);
        assertEquals(200, downgraded.statusCode(), downgraded.body());
        assertEquals("1.0.0", invoke("fixture.echo", Map.of("message", "x"), null, null).path("output").path("version").asText());
    }

    @Test
    void additivePluginsConflictIsAtomicAndDisableIsIsolated() throws Exception {
        String echoId = "com.example.multi.echo";
        String otherId = "com.example.multi.other";
        PluginFixtureInstaller.install(WORK_ROOT, echoId, "1.0.0", EchoPlugin.class, PluginFixtureInstaller.echoSchema(), List.of(), List.of());
        PluginFixtureInstaller.install(WORK_ROOT, otherId, "1.0.0", OtherPlugin.class, Map.of("type", "object"), List.of(), List.of());
        refresh();
        assertEquals(200, enable(echoId, "1.0.0", null).statusCode());
        assertEquals(200, enable(otherId, "1.0.0", null).statusCode());
        assertNotNull(findTool("fixture.echo"));
        assertNotNull(findTool("fixture.other"));
        assertEquals("ok", invoke("fixture.other", Map.of(), null, null).path("output").path("other").asText());

        String conflictId = "com.example.multi.conflict";
        PluginFixtureInstaller.install(WORK_ROOT, conflictId, "1.0.0", DualConflictPlugin.class, Map.of("type", "object"), List.of(), List.of());
        refresh();
        HttpResponse<String> conflict = enable(conflictId, "1.0.0", null);
        assertEquals(409, conflict.statusCode(), conflict.body());
        assertTrue(conflict.body().contains("CONTRIBUTION_KEY_CONFLICT"));
        assertTrue(findTool("fixture.dual-only") == null);
        assertNotNull(findTool("fixture.echo"));

        assertEquals(200, disable(echoId).statusCode());
        assertTrue(findTool("fixture.echo") == null);
        assertNotNull(findTool("fixture.other"));
        assertEquals("ok", invoke("fixture.other", Map.of(), null, null).path("output").path("other").asText());
        assertEquals(404, post("/api/v1/tools/fixture.echo/invoke", Map.of("arguments", Map.of("message", "gone"))).statusCode());
    }

    @Test
    void dependenciesFailuresAndCancellationRecords() throws Exception {
        String missingId = "com.example.dep.missing";
        PluginFixtureInstaller.install(WORK_ROOT, missingId, "1.0.0", EchoPlugin.class, PluginFixtureInstaller.echoSchema(), List.of("com.example.dep.absent"), List.of());
        String cycleA = "com.example.cycle.a";
        String cycleB = "com.example.cycle.b";
        PluginFixtureInstaller.install(WORK_ROOT, cycleA, "1.0.0", OtherPlugin.class, Map.of("type", "object"), List.of(cycleB), List.of());
        PluginFixtureInstaller.install(WORK_ROOT, cycleB, "1.0.0", OtherPlugin.class, Map.of("type", "object"), List.of(cycleA), List.of());
        String optionalId = "com.example.dep.optional";
        PluginFixtureInstaller.install(WORK_ROOT, optionalId, "1.0.0", OtherPlugin.class, Map.of("type", "object"), List.of(), List.of("com.example.optional.absent"));
        refresh();
        HttpResponse<String> missing = enable(missingId, "1.0.0", null);
        assertEquals(409, missing.statusCode());
        assertTrue(missing.body().contains("PLUGIN_DEPENDENCY_MISSING"));
        HttpResponse<String> cycle = enable(cycleA, "1.0.0", null);
        assertEquals(409, cycle.statusCode(), cycle.body());
        assertTrue(cycle.body().contains("PLUGIN_DEPENDENCY_CYCLE"));
        assertEquals(200, enable(optionalId, "1.0.0", null).statusCode());
        assertEquals(200, disable(optionalId).statusCode());

        String slowId = "com.example.slow";
        PluginFixtureInstaller.install(WORK_ROOT, slowId, "1.0.0", EchoPlugin.class, PluginFixtureInstaller.echoSchema(), List.of(), List.of());
        refresh();
        assertEquals(200, enable(slowId, "1.0.0", Map.of("mode", "slow", "delayMs", 10000)).statusCode());
        String invokeBody = MAPPER.writeValueAsString(Map.of("arguments", Map.of("message", "slow")));
        CompletableFuture<HttpResponse<String>> pending = client.sendAsync(HttpRequest.newBuilder(uri("/api/v1/tools/fixture.echo/invoke"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(invokeBody)).build(), HttpResponse.BodyHandlers.ofString());
        Path callsDir = WORK_ROOT.resolve(".aether/tool-calls");
        String callId = null;
        for (int i = 0; i < 100 && callId == null; i++) {
            Thread.sleep(50);
            if (Files.isDirectory(callsDir)) {
                try (Stream<Path> calls = Files.list(callsDir)) {
                    for (Path file : calls.filter(f -> f.toString().endsWith(".json")).toList()) {
                        JsonNode record = json(Files.readString(file));
                        if ("running".equals(record.path("status").asText()) && "fixture.echo".equals(record.path("toolName").asText())) {
                            callId = record.path("toolCallId").asText();
                        }
                    }
                }
            }
        }
        assertNotNull(callId);
        assertEquals(200, disable(slowId).statusCode());
        HttpResponse<String> completed = pending.get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(200, completed.statusCode(), completed.body());
        JsonNode terminal = get("/api/v1/tool-calls/" + callId);
        assertEquals("canceled", terminal.path("status").asText());
        assertFalse(terminal.path("ok").asBoolean());
        assertEquals("TOOL_CANCELED", terminal.path("error").path("code").asText());
        assertFalse(terminal.path("finishedAt").isNull());

        String thrower = "com.example.thrower";
        PluginFixtureInstaller.install(WORK_ROOT, thrower, "1.0.0", EchoPlugin.class, PluginFixtureInstaller.echoSchema(), List.of(), List.of());
        refresh();
        assertEquals(200, enable(thrower, "1.0.0", Map.of("mode", "throw")).statusCode());
        JsonNode failed = invoke("fixture.echo", Map.of("message", "boom"), null, null);
        assertEquals("failed", failed.path("status").asText());
        assertFalse(failed.path("ok").asBoolean());
        assertEquals(200, send("GET", "/api/v1/health", null, Map.of()).statusCode());
        assertEquals("succeeded", invoke("system-info", Map.of(), null, null).path("status").asText());
        assertEquals(200, disable(thrower).statusCode());
    }

    @Test
    void classloaderIsolatesSameNamedHelperAndTimeoutIsRecorded() throws Exception {
        String alpha = "com.example.shared.alpha";
        String beta = "com.example.shared.beta";
        PluginFixtureInstaller.installSharedLibPlugin(WORK_ROOT, alpha, "1.0.0", "helper-alpha-v1", "fixture.shared.alpha");
        PluginFixtureInstaller.installSharedLibPlugin(WORK_ROOT, beta, "1.0.0", "helper-beta-v2", "fixture.shared.beta");
        refresh();
        assertEquals(200, enable(alpha, "1.0.0", null).statusCode());
        assertEquals(200, enable(beta, "1.0.0", null).statusCode());
        assertEquals("helper-alpha-v1", invoke("fixture.shared.alpha", Map.of(), null, null).path("output").path("tag").asText());
        assertEquals("helper-beta-v2", invoke("fixture.shared.beta", Map.of(), null, null).path("output").path("tag").asText());
        assertEquals("helper-alpha-v1", invoke("fixture.shared.alpha", Map.of(), null, null).path("output").path("tag").asText());
        assertEquals(200, disable(alpha).statusCode());
        assertEquals(200, disable(beta).statusCode());

        String slow = "com.example.timeout";
        PluginFixtureInstaller.install(WORK_ROOT, slow, "1.0.0", EchoPlugin.class, PluginFixtureInstaller.echoSchema(), List.of(), List.of());
        refresh();
        assertEquals(200, enable(slow, "1.0.0", Map.of("mode", "slow", "delayMs", 5000)).statusCode());
        JsonNode timed = invoke("fixture.echo", Map.of("message", "too-slow"), 120L, null);
        assertEquals("timedOut", timed.path("status").asText());
        assertFalse(timed.path("ok").asBoolean());
        assertEquals("TOOL_TIMEOUT", timed.path("error").path("code").asText());
        JsonNode stored = get("/api/v1/tool-calls/" + timed.path("toolCallId").asText());
        assertEquals("timedOut", stored.path("status").asText());
        assertEquals(200, disable(slow).statusCode());
        assertEquals(200, send("GET", "/api/v1/health", null, Map.of()).statusCode());
    }

    @Test
    void uninstallRemovesFilesAndTombstonesIt() throws Exception {
        String id = "com.example.uninstall";
        Path dir = PluginFixtureInstaller.install(WORK_ROOT, id, "1.0.0", EchoPlugin.class, PluginFixtureInstaller.echoSchema(), List.of(), List.of());
        refresh();
        assertEquals(200, enable(id, "1.0.0", null).statusCode());
        HttpResponse<String> removed = send("DELETE", "/api/v1/plugins/" + id + "/versions/1.0.0", null, Map.of());
        assertEquals(200, removed.statusCode(), removed.body());
        assertFalse(Files.exists(dir));
        assertTrue(findTool("fixture.echo") == null);
        JsonNode body = json(removed.body());
        assertEquals(id, body.path("tombstones").get(body.path("tombstones").size() - 1).path("pluginId").asText());
        assertEquals(404, post("/api/v1/plugins/" + id + "/versions/1.0.0/enable", Map.of()).statusCode());
    }

    @Test
    void modelOnlyPluginFillsModelProviderSlotAndIsRevokedOnDisable() throws Exception {
        String id = "com.example.modelonly";
        PluginFixtureInstaller.installModelProvider(WORK_ROOT, id, "1.0.0", ModelOnlyPlugin.class);
        refresh();
        assertTrue(overviewProvider("fixture.model") == null);

        HttpResponse<String> enabled = enable(id, "1.0.0", null);
        assertEquals(200, enabled.statusCode(), enabled.body());
        JsonNode provider = overviewProvider("fixture.model");
        assertNotNull(provider);
        assertEquals("Fixture Model", provider.path("displayName").asText());
        assertEquals(id, provider.path("owner").asText());

        Map<String, Object> chat = new LinkedHashMap<>();
        chat.put("model", "fixture-model");
        chat.put("messages", List.of(Map.of("role", "user", "content", "hello")));
        HttpResponse<String> answer = post("/api/v1/models/chat?provider=fixture.model", chat);
        assertEquals(200, answer.statusCode(), answer.body());
        JsonNode result = json(answer.body());
        assertEquals("fixture.model", result.path("response").path("provider").asText());
        assertEquals("model:hello", result.path("response").path("choices").get(0).path("content").asText());
        assertEquals(5L, result.path("usage").path("totalTokens").asLong());
        JsonNode call = get("/api/v1/model-calls/" + result.path("callId").asText()).path("call");
        assertEquals("succeeded", call.path("status").asText());
        assertEquals("plugin", call.path("providerSource").asText());
        JsonNode ledger = get("/api/v1/observability/tokens?granularity=total&providerId=fixture.model&model=fixture-model");
        assertEquals(1, ledger.path("summary").path("requests").asInt());
        assertEquals(5, ledger.path("summary").path("totalTokens").asInt());
        assertEquals(1, ledger.path("summary").path("unpricedRequests").asInt());
        assertEquals("fixture.model", ledger.path("models").get(0).path("providerId").asText());
        assertEquals("fixture-model", ledger.path("models").get(0).path("label").asText());
        assertEquals("plugin", ledger.path("models").get(0).path("providerSource").asText());

        assertEquals(200, disable(id).statusCode());
        assertTrue(overviewProvider("fixture.model") == null);
        assertEquals(404, post("/api/v1/models/chat?provider=fixture.model", chat).statusCode());
    }

    @Test
    void pricingPolicySlotIsExclusiveQuotesAndFallsBackToBuiltinTable() throws Exception {
        String first = "com.example.pricing.first";
        String second = "com.example.pricing.second";
        PluginFixtureInstaller.installPricingPolicy(WORK_ROOT, first, "1.0.0", PricingOnlyPlugin.class);
        refresh();
        HttpResponse<String> enabled = enable(first, "1.0.0", Map.of("promptPerMillion", 2.0, "completionPerMillion", 6.0));
        assertEquals(200, enabled.statusCode(), enabled.body());

        JsonNode active = get("/api/v1/pricing").path("activePluginPolicy");
        assertFalse(active.isNull());
        assertEquals(first, active.path("owner").asText());
        assertEquals("fixture.flat-pricing", active.path("name").asText());
        assertEquals("plugin:" + first + "@1.0.0:fixture.flat-pricing", active.path("source").asText());

        ModelUsage usage = new ModelUsage(1_000_000L, 500_000L, 1_500_000L, 0L, 0L);
        PricingOutcome quoted = pricing.quote(usage, "dynamic-provider", "config", "dynamic-model");
        assertEquals("priced", quoted.status());
        assertFalse(quoted.fallback());
        assertTrue(quoted.policy().startsWith("plugin:" + first + "@1.0.0:"));
        assertEquals(2.0, quoted.promptCost(), 1e-9);
        assertEquals(3.0, quoted.completionCost(), 1e-9);
        assertEquals(5.0, quoted.totalCost(), 1e-9);
        assertEquals(200, enable(first, "1.0.0", Map.of("mode", "throw")).statusCode());
        PricingOutcome hotFallback = pricing.quote(usage, "dynamic-provider", "config", "dynamic-model");
        assertTrue(hotFallback.fallback(), "same-version hot config should turn the pricing plugin into fallback mode");
        assertTrue(hotFallback.note().contains("fixture pricing failure"), hotFallback.note());
        assertEquals(200, enable(first, "1.0.0", Map.of("mode", "normal")).statusCode());

        PluginFixtureInstaller.installPricingPolicy(WORK_ROOT, second, "1.0.0", PricingOnlyPlugin.class);
        refresh();
        HttpResponse<String> conflict = enable(second, "1.0.0", Map.of());
        assertEquals(409, conflict.statusCode(), conflict.body());
        assertEquals(first, get("/api/v1/pricing").path("activePluginPolicy").path("owner").asText());
        assertEquals("PRICING_POLICY_OCCUPIED", json(conflict.body()).path("error").path("code").asText());

        assertEquals(200, disable(first).statusCode());
        assertTrue(get("/api/v1/pricing").path("activePluginPolicy").isNull());
        PricingOutcome builtin = pricing.quote(usage, "basalt-local", "config", "any-model");
        assertEquals("priced", builtin.status());
        assertEquals("builtin:price-table", builtin.policy());
        assertEquals(0.0, builtin.totalCost(), 1e-9);
        PricingOutcome unpriced = pricing.quote(usage, "unknown-provider", "config", "any-model");
        assertEquals("unpriced", unpriced.status());
        assertTrue(unpriced.totalCost() == null);
    }

    @Test
    void pricingPluginFailureTimeoutAndCurrencyMismatchFallBackWithoutBreakingQuotes() throws Exception {
        ModelUsage usage = new ModelUsage(2_000_000L, 1_000_000L, 3_000_000L, 0L, 0L);
        for (String mode : List.of("throw", "slow")) {
            String id = "com.example.pricing." + mode;
            PluginFixtureInstaller.installPricingPolicy(WORK_ROOT, id, "1.0.0", PricingOnlyPlugin.class);
            refresh();
            assertEquals(200, enable(id, "1.0.0", Map.of("mode", mode)).statusCode());
            long started = System.nanoTime();
            PricingOutcome outcome = pricing.quote(usage, "basalt-local", "config", "failure-model");
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            assertTrue(outcome.fallback(), mode);
            assertEquals("priced", outcome.status(), mode);
            assertEquals("builtin:price-table", outcome.policy(), mode);
            assertTrue(outcome.note().contains("plugin fallback"), outcome.note());
            if ("slow".equals(mode)) {
                assertTrue(elapsedMs >= 1400, "timeout should take about 1500ms but was " + elapsedMs);
            }
            assertEquals(200, disable(id).statusCode());
        }

        String mismatch = "com.example.pricing.currency";
        PluginFixtureInstaller.installPricingPolicy(WORK_ROOT, mismatch, "1.0.0", PricingOnlyPlugin.class);
        refresh();
        assertEquals(200, enable(mismatch, "1.0.0", Map.of("currency", "EUR")).statusCode());
        PricingOutcome outcome = pricing.quote(usage, "basalt-local", "config", "currency-model");
        assertTrue(outcome.fallback());
        assertEquals("USD", outcome.currency());
        assertTrue(outcome.note().contains("plugin currency EUR != host currency USD"), outcome.note());
        assertEquals(200, disable(mismatch).statusCode());
    }

    @Test
    @Order(99)
    void toolCallListingIsFilteredNewestFirstAndSummaryOnly() throws Exception {
        JsonNode first = invoke("system-info", Map.of(), null, null);
        JsonNode second = invoke("system-info", Map.of(), null, null);
        String firstId = first.path("toolCallId").asText();
        String secondId = second.path("toolCallId").asText();

        JsonNode page = get("/api/v1/tool-calls?limit=1");
        assertTrue(page.path("ok").asBoolean(), page.toString());
        assertTrue(page.path("total").asInt() >= 2, page.toString());
        assertEquals(1, page.path("limit").asInt());
        assertEquals(1, page.path("calls").size(), page.toString());
        assertEquals(secondId, page.path("calls").get(0).path("toolCallId").asText(), page.toString());
        assertTrue(page.path("counts").path("succeeded").asInt() >= 2, page.toString());
        assertTrue(page.path("counts").has("succeeded"), page.toString());
        assertFalse(page.path("calls").get(0).has("output"), "list summaries must not include full output");
        assertFalse(page.path("calls").get(0).has("logRef"));
        assertFalse(page.path("calls").get(0).has("artifacts"));
        assertEquals("system-info", page.path("calls").get(0).path("toolName").asText());

        JsonNode filtered = get("/api/v1/tool-calls?limit=5&toolName=system-info&status=succeeded");
        assertTrue(filtered.path("total").asInt() >= 2, filtered.toString());
        assertTrue(filtered.path("calls").size() >= 1 && filtered.path("calls").size() <= 5, filtered.toString());
        for (JsonNode call : filtered.path("calls")) {
            assertEquals("system-info", call.path("toolName").asText());
            assertEquals("succeeded", call.path("status").asText());
            assertFalse(call.has("output"));
        }
        assertEquals("system-info", filtered.path("filters").path("toolName").asText());
        assertEquals("succeeded", filtered.path("filters").path("status").asText());

        JsonNode none = get("/api/v1/tool-calls?taskId=task-does-not-exist");
        assertEquals(0, none.path("total").asInt(), none.toString());
        assertEquals(0, none.path("calls").size());
        JsonNode badStatus = get("/api/v1/tool-calls?status=no-such-status");
        assertEquals(0, badStatus.path("total").asInt(), badStatus.toString());

        // The single-call endpoint still exposes the full stored output.
        JsonNode detail = get("/api/v1/tool-calls/" + firstId);
        assertTrue(detail.path("output").isObject(), detail.toString());
        assertTrue(firstId.startsWith("tc-"));
    }

    private JsonNode overviewProvider(String name) throws Exception {
        for (JsonNode provider : get("/api/v1/models").path("pluginProviders")) {
            if (name.equals(provider.path("name").asText())) {
                return provider;
            }
        }
        return null;
    }
}
