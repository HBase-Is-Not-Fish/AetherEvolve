package com.zhiyong.HuJing.AetherEvolve.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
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
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.example.fixture.router.MultiRouterPlugin;
import com.example.fixture.router.RouterOnlyPlugin;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 0.0.6.0 ModelRouter integration tests (kept as cumulative regression in 0.0.7.0):
 * explicit model lock (routing bypassed), Auto mode built-in complexity routing by 1..10 model stars within a single
 * source, user-editable star preferences, shape signals/config hot updates, plugin replacement and single-active slot,
 * plugin failure/timeout/invalid-target fallback to the built-in decision, streaming, and recording across call
 * records, token ledger and O0 events.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RoutingHostIntegrationTest {
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private static final Path WORK_ROOT = createWorkRoot();
    private static final HttpServer STUB = startStub();
    private static final String BASALT = "basalt-local";
    private static final String SIMPLE_MODEL = "Qwen4-35B-A3B";
    private static final String COMPLEX_MODEL = "Qwen3.8-Flash-Next";
    private static final String LOCAL = "route-local";
    private static final String REMOTE = "route-remote";
    private static final String LOCAL_MODEL = "local-simple";
    private static final String REMOTE_MODEL = "remote-default";
    private static final String ROUTER_ID = "com.example.router.first";
    private static final String ROUTER_VERSION = "1.0.0";
    private static final String ROUTER_SOURCE = "plugin:" + ROUTER_ID + "@" + ROUTER_VERSION + ":fixture.router";
    private static final List<String> DEFAULT_KEYWORDS = List.of("分析", "设计", "证明", "推理", "规划", "比较", "对比", "架构",
            "重构", "优化", "排查", "调试", "实现", "详细说明", "一步一步", "step by step", "analyze", "analyse", "design",
            "prove", "reason", "plan", "architecture", "refactor", "optimize", "debug", "implement", "compare", "strategy",
            "trade-off");
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @Value("${local.server.port}")
    private int port;
    private String token;

    private static Path createWorkRoot() {
        try {
            return Files.createTempDirectory("aether-routing-integration-").toAbsolutePath().normalize();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @DynamicPropertySource
    static void register(DynamicPropertyRegistry registry) {
        registry.add("aether.work-root", () -> WORK_ROOT.toString());
    }

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/basalt/v1/models", exchange -> respondJson(exchange, 200, basaltModelsJson()));
            server.createContext("/local/v1/models", exchange -> respondJson(exchange, 200, modelsJson(LOCAL_MODEL)));
            server.createContext("/remote/v1/models", exchange -> respondJson(exchange, 200, modelsJson(REMOTE_MODEL)));
            server.createContext("/basalt/v1/chat/completions", exchange -> chat(exchange, "basalt"));
            server.createContext("/local/v1/chat/completions", exchange -> chat(exchange, "local"));
            server.createContext("/remote/v1/chat/completions", exchange -> chat(exchange, "remote"));
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String modelsJson(String model) {
        return "{\"object\":\"list\",\"data\":[{\"id\":\"" + model
                + "\",\"object\":\"model\",\"owned_by\":\"routing-stub\",\"context_length\":4096,"
                + "\"architecture\":{\"input_modalities\":[\"text\",\"image\"]}}]}";
    }

    private static String basaltModelsJson() {
        return "{\"object\":\"list\",\"data\":[{\"id\":\"" + COMPLEX_MODEL
                + "\",\"object\":\"model\",\"owned_by\":\"basalt\",\"context_length\":1048576,"
                + "\"architecture\":{\"input_modalities\":[\"text\",\"image\"]}},{\"id\":\"" + SIMPLE_MODEL
                + "\",\"object\":\"model\",\"owned_by\":\"basalt\",\"context_length\":1048576,"
                + "\"architecture\":{\"input_modalities\":[\"text\",\"image\"]}}]}";
    }

    private static void respondJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] out = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, out.length);
        exchange.getResponseBody().write(out);
        exchange.close();
    }

    private static String usageFor(String label, String model) {
        if ("basalt".equals(label)) {
            return COMPLEX_MODEL.equals(model)
                    ? "{\"prompt_tokens\":7,\"completion_tokens\":5,\"total_tokens\":12}"
                    : "{\"prompt_tokens\":4,\"completion_tokens\":2,\"total_tokens\":6}";
        }
        if ("local".equals(label)) {
            return "{\"prompt_tokens\":4,\"completion_tokens\":2,\"total_tokens\":6}";
        }
        return "{\"prompt_tokens\":5,\"completion_tokens\":4,\"total_tokens\":9}";
    }

    private static void chat(HttpExchange exchange, String label) throws IOException {
        JsonNode body = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
        String model = body.path("model").asText();
        String content = label + ":" + model;
        String usage = usageFor(label, model);
        boolean stream = body.path("stream").asBoolean(false);
        if (!stream) {
            respondJson(exchange, 200, "{\"id\":\"chatcmpl-route\",\"model\":\"" + model
                    + "\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"" + content
                    + "\"},\"finish_reason\":\"stop\"}],\"usage\":" + usage + "}");
            return;
        }
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        try (var out = exchange.getResponseBody()) {
            write(out, "data: {\"id\":\"stream-route\",\"model\":\"" + model
                    + "\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"" + content
                    + "\"},\"finish_reason\":null}]}\n\n");
            write(out, "data: {\"id\":\"stream-route\",\"model\":\"" + model
                    + "\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":" + usage + "}\n\n");
            write(out, "data: [DONE]\n\n");
        } catch (IOException ignored) {
        }
        exchange.close();
    }

    private static void write(java.io.OutputStream output, String text) throws IOException {
        output.write(text.getBytes(StandardCharsets.UTF_8));
        output.flush();
    }

    @AfterAll
    static void cleanup() {
        STUB.stop(0);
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
    void prepare() throws Exception {
        HttpResponse<String> login = send("POST", "/api/v1/auth/login", Map.of("username", "AetherEvolve", "password", "123456"), Map.of());
        assertEquals(200, login.statusCode(), login.body());
        token = MAPPER.readTree(login.body()).path("accessToken").asText();
        resetPlugins();
        resetRoutingConfig();
        configureBasaltStub();
        resetBasaltStars();
    }

    private void resetPlugins() throws Exception {
        for (JsonNode plugin : get("/api/v1/plugins").path("plugins")) {
            if (!plugin.path("activeVersion").isNull()) {
                assertEquals(200, post("/api/v1/plugins/" + plugin.path("id").asText() + "/disable", null).statusCode());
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
        assertEquals(200, post("/api/v1/plugins/refresh", null).statusCode());
    }

    private void resetRoutingConfig() throws Exception {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("enabled", true);
        config.put("maxSimpleChars", 2000);
        config.put("maxSimpleMessages", 6);
        config.put("complexIfTools", true);
        config.put("complexIfImages", true);
        config.put("complexKeywords", DEFAULT_KEYWORDS);
        HttpResponse<String> response = put("/api/v1/routing", config);
        assertEquals(200, response.statusCode(), response.body());
    }

    private void configureBasaltStub() throws Exception {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("id", BASALT);
        source.put("displayName", "Basalt Local");
        source.put("type", "openai-compatible");
        source.put("baseUrl", "http://127.0.0.1:" + STUB.getAddress().getPort() + "/basalt/v1");
        source.put("apiKey", "basalt-local");
        source.put("fallbackBaseUrls", List.of());
        source.put("timeoutMs", 5000);
        source.put("enabled", true);
        HttpResponse<String> updated = put("/api/v1/models/providers/" + BASALT, source);
        assertEquals(200, updated.statusCode(), updated.body());
        HttpResponse<String> discovered = post("/api/v1/models/providers/" + BASALT + "/discover?refresh=true", null);
        assertEquals(200, discovered.statusCode(), discovered.body());
    }

    private void resetBasaltStars() throws Exception {
        for (String model : List.of(SIMPLE_MODEL, COMPLEX_MODEL)) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("modelId", model);
            body.put("costStars", null);
            body.put("performanceStars", null);
            HttpResponse<String> response = put("/api/v1/models/providers/" + BASALT + "/model-preferences", body);
            assertEquals(200, response.statusCode(), response.body());
        }
        // Behave like an operator who registered the cheapest and strongest local models (defaults are all 5/5).
        List<Map<String, Object>> ratings = new ArrayList<>();
        ratings.add(new LinkedHashMap<>(Map.of("modelId", SIMPLE_MODEL, "costStars", 3, "performanceStars", 6)));
        ratings.add(new LinkedHashMap<>(Map.of("modelId", COMPLEX_MODEL, "costStars", 8, "performanceStars", 9)));
        for (Map<String, Object> rating : ratings) {
            HttpResponse<String> response = put("/api/v1/models/providers/" + BASALT + "/model-preferences", rating);
            assertEquals(200, response.statusCode(), response.body());
        }
    }

    private void configureAuxSources() throws Exception {
        for (String[] item : new String[][]{{LOCAL, "/local/v1"}, {REMOTE, "/remote/v1"}}) {
            Map<String, Object> source = new LinkedHashMap<>();
            source.put("id", item[0]);
            source.put("displayName", item[0]);
            source.put("type", "openai-compatible");
            source.put("baseUrl", "http://127.0.0.1:" + STUB.getAddress().getPort() + item[1]);
            source.put("apiKey", "sk-route-test");
            source.put("fallbackProviders", List.of());
            source.put("timeoutMs", 5000);
            HttpResponse<String> upsert = post("/api/v1/models/providers", source);
            assertEquals(200, upsert.statusCode(), upsert.body());
            HttpResponse<String> discovered = post("/api/v1/models/providers/" + item[0] + "/discover?refresh=true", null);
            assertEquals(200, discovered.statusCode(), discovered.body());
        }
    }

    private HttpResponse<String> send(String method, String path, Object body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        headers.forEach(builder::header);
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)));
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode get(String path) throws Exception {
        HttpResponse<String> response = send("GET", path, null, Map.of());
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(response.body());
    }

    private HttpResponse<String> post(String path, Object body) throws Exception {
        return send("POST", path, body, Map.of());
    }

    private HttpResponse<String> put(String path, Object body) throws Exception {
        return send("PUT", path, body, Map.of());
    }

    private HttpResponse<String> chat(String provider, String model, Object messages, boolean auto, boolean stream, Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("stream", stream);
        if (auto) {
            body.put("routing", "auto");
        }
        body.putAll(extra);
        return post("/api/v1/models/chat?provider=" + provider, body);
    }

    private HttpResponse<String> lockedChat(String provider, String model, String text) throws Exception {
        return chat(provider, model, List.of(question(text)), false, false, Map.of());
    }

    private HttpResponse<String> autoChat(String provider, String model, Object messages, Map<String, Object> extra) throws Exception {
        return chat(provider, model, messages, true, false, extra);
    }

    private JsonNode tokenSummary(String provider, String model) throws Exception {
        return get("/api/v1/observability/tokens?granularity=total&providerId=" + provider + "&model=" + model).path("summary");
    }

    private Map<String, Object> question(String text) {
        return Map.of("role", "user", "content", text);
    }

    private void installRouter(String id, Class<?> pluginClass) throws Exception {
        PluginFixtureInstaller.installModelRouter(WORK_ROOT, id, ROUTER_VERSION, pluginClass);
        assertEquals(200, post("/api/v1/plugins/refresh", null).statusCode());
    }

    private HttpResponse<String> enableRouter(String id, Map<String, Object> config) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("config", config);
        return post("/api/v1/plugins/" + id + "/versions/" + ROUTER_VERSION + "/enable", body);
    }

    private Map<String, Object> targetConfig(String provider, String model, String reason) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("mode", "normal");
        config.put("targetProviderId", provider);
        config.put("targetModel", model);
        config.put("reason", reason);
        return config;
    }

    private Map<String, Object> failureConfig(String mode) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("mode", mode);
        return config;
    }

    private static int stars(JsonNode provider, String modelId, String field) {
        for (JsonNode model : provider.path("models")) {
            if (modelId.equals(model.path("id").asText())) {
                return model.path(field).asInt();
            }
        }
        throw new AssertionError("model not found: " + modelId);
    }

    private static JsonNode provider(JsonNode overview, String id) {
        for (JsonNode provider : overview.path("providers")) {
            if (id.equals(provider.path("id").asText())) {
                return provider;
            }
        }
        throw new AssertionError("provider not found: " + id);
    }

    private static JsonNode model(JsonNode overview, String providerId, String modelId) {
        for (JsonNode model : provider(overview, providerId).path("models")) {
            if (modelId.equals(model.path("id").asText())) {
                return model;
            }
        }
        throw new AssertionError("model not found: " + providerId + "/" + modelId);
    }

    private void assertNoPromptLeak(JsonNode events, String prompt) {
        assertFalse(events.toString().contains(prompt), "prompt content must not enter O0 events");
        assertFalse(events.toString().contains("base64,"), "image data URL must not enter O0 events");
    }

    @Test
    void lockedCallsBypassBuiltinAndPluginRouting() throws Exception {
        JsonNode flashBefore = tokenSummary(BASALT, COMPLEX_MODEL);
        JsonNode simpleBefore = tokenSummary(BASALT, SIMPLE_MODEL);
        JsonNode routing = get("/api/v1/routing");
        assertEquals(true, routing.path("builtinRouter").path("enabled").asBoolean());
        assertTrue(routing.path("activePluginRouter").isNull());

        HttpResponse<String> answer = lockedChat(BASALT, COMPLEX_MODEL, "锁定模型的简单问题");
        assertEquals(200, answer.statusCode(), answer.body());
        JsonNode result = MAPPER.readTree(answer.body());
        assertEquals("basalt:" + COMPLEX_MODEL, result.path("response").path("choices").get(0).path("content").asText());
        assertEquals(12, result.path("usage").path("totalTokens").asInt());
        JsonNode route = result.path("routing");
        assertEquals("locked", route.path("status").asText());
        assertEquals("explicit:model-lock", route.path("router").asText());
        assertEquals("explicit model lock: routing bypassed", route.path("reason").asText());
        assertEquals(BASALT, route.path("requestedProviderId").asText());
        assertEquals(COMPLEX_MODEL, route.path("requestedModel").asText());
        assertEquals(BASALT, route.path("defaultProviderId").asText());
        assertEquals(COMPLEX_MODEL, route.path("defaultModel").asText());
        assertEquals(BASALT, route.path("selectedProviderId").asText());
        assertEquals(COMPLEX_MODEL, route.path("selectedModel").asText());
        assertFalse(route.path("changed").asBoolean());
        assertTrue(route.path("complexity").isNull());
        assertTrue(route.path("complexityReason").isNull());
        assertTrue(route.path("fallbackReason").isNull());

        String callId = result.path("callId").asText();
        JsonNode call = get("/api/v1/model-calls/" + callId).path("call");
        assertEquals("succeeded", call.path("status").asText());
        assertEquals(BASALT, call.path("providerId").asText());
        assertEquals(COMPLEX_MODEL, call.path("model").asText());
        assertEquals("locked", call.path("routing").path("status").asText());
        assertEquals("explicit:model-lock", call.path("routing").path("router").asText());
        JsonNode events = get("/api/v1/execution/events?callId=" + callId);
        assertEquals(2, events.path("events").size(), events.toString());
        for (JsonNode event : events.path("events")) {
            assertEquals("locked", event.path("payload").path("routing").path("status").asText());
            assertEquals("explicit:model-lock", event.path("payload").path("routing").path("router").asText());
            assertEquals(COMPLEX_MODEL, event.path("payload").path("model").asText());
        }
        assertNoPromptLeak(events, "锁定模型的简单问题");

        JsonNode flashAfter = tokenSummary(BASALT, COMPLEX_MODEL);
        JsonNode simpleAfter = tokenSummary(BASALT, SIMPLE_MODEL);
        assertEquals(flashBefore.path("requests").asInt() + 1, flashAfter.path("requests").asInt());
        assertEquals(flashBefore.path("totalTokens").asInt() + 12, flashAfter.path("totalTokens").asInt());
        assertEquals(simpleBefore.path("requests").asInt(), simpleAfter.path("requests").asInt());

        // Even a throwing router plugin must not be consulted for a locked call.
        installRouter(ROUTER_ID, RouterOnlyPlugin.class);
        assertEquals(200, enableRouter(ROUTER_ID, failureConfig("throw")).statusCode());
        JsonNode owned = get("/api/v1/routing").path("activePluginRouter");
        assertEquals(ROUTER_SOURCE, owned.path("source").asText());
        HttpResponse<String> lockedAgain = lockedChat(BASALT, COMPLEX_MODEL, "插件启用时锁定模型");
        assertEquals(200, lockedAgain.statusCode(), lockedAgain.body());
        JsonNode lockedResult = MAPPER.readTree(lockedAgain.body());
        assertEquals("basalt:" + COMPLEX_MODEL, lockedResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals("locked", lockedResult.path("routing").path("status").asText());
        assertEquals("explicit:model-lock", lockedResult.path("routing").path("router").asText());
        assertTrue(lockedResult.path("routing").path("fallbackReason").isNull());
    }

    @Test
    void autoUsesBuiltinComplexityStarsWithinSingleSource() throws Exception {
        JsonNode flashBefore = tokenSummary(BASALT, COMPLEX_MODEL);
        JsonNode simpleBefore = tokenSummary(BASALT, SIMPLE_MODEL);
        JsonNode overview = get("/api/v1/models");
        assertEquals(1, overview.path("providers").size(), "test should start with a single LLM source");
        assertEquals("builtin:complexity", overview.path("routing").path("builtinRouter").path("name").asText());
        JsonNode routingConfig = get("/api/v1/routing");
        assertEquals(true, routingConfig.path("builtinRouter").path("enabled").asBoolean());
        assertEquals(2000, routingConfig.path("builtinRouter").path("maxSimpleChars").asInt());
        assertEquals(6, routingConfig.path("builtinRouter").path("maxSimpleMessages").asInt());
        assertEquals(true, routingConfig.path("builtinRouter").path("complexIfTools").asBoolean());
        assertEquals(true, routingConfig.path("builtinRouter").path("complexIfImages").asBoolean());
        assertTrue(routingConfig.path("builtinRouter").path("complexKeywords").toString().contains("证明"));
        assertEquals(1000, routingConfig.path("pluginTimeoutMs").asInt());
        assertTrue(routingConfig.path("activePluginRouter").isNull());
        assertEquals(3, stars(provider(overview, BASALT), SIMPLE_MODEL, "costStars"));
        assertEquals(6, stars(provider(overview, BASALT), SIMPLE_MODEL, "performanceStars"));
        assertEquals("manual", model(overview, BASALT, SIMPLE_MODEL).path("costStarsSource").asText());
        assertEquals(8, stars(provider(overview, BASALT), COMPLEX_MODEL, "costStars"));
        assertEquals(9, stars(provider(overview, BASALT), COMPLEX_MODEL, "performanceStars"));

        // Simple request with default target Flash -> cheapest candidate Qwen4-35B-A3B (same single source).
        HttpResponse<String> simpleAnswer = autoChat(BASALT, COMPLEX_MODEL, List.of(question("你好，今天天气怎么样？")), Map.of());
        assertEquals(200, simpleAnswer.statusCode(), simpleAnswer.body());
        JsonNode simpleResult = MAPPER.readTree(simpleAnswer.body());
        assertEquals("basalt:" + SIMPLE_MODEL, simpleResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals(6, simpleResult.path("usage").path("totalTokens").asInt());
        JsonNode simpleRoute = simpleResult.path("routing");
        assertEquals("routed", simpleRoute.path("status").asText());
        assertEquals("builtin:complexity", simpleRoute.path("router").asText());
        assertEquals("simple", simpleRoute.path("complexity").asText());
        assertTrue(simpleRoute.path("complexityReason").asText().contains("no tools/images/keywords"), simpleRoute.toString());
        assertEquals(BASALT, simpleRoute.path("requestedProviderId").asText());
        assertEquals(COMPLEX_MODEL, simpleRoute.path("requestedModel").asText());
        assertEquals(COMPLEX_MODEL, simpleRoute.path("defaultModel").asText());
        assertEquals(BASALT, simpleRoute.path("selectedProviderId").asText());
        assertEquals(SIMPLE_MODEL, simpleRoute.path("selectedModel").asText());
        assertTrue(simpleRoute.path("changed").asBoolean());
        assertTrue(simpleRoute.path("reason").asText().contains("builtin-complexity: simple -> basalt-local/" + SIMPLE_MODEL));
        assertTrue(simpleRoute.path("reason").asText().contains("costStars=3"));
        assertTrue(simpleRoute.path("fallbackReason").isNull());
        String simpleCallId = simpleResult.path("callId").asText();
        JsonNode simpleCall = get("/api/v1/model-calls/" + simpleCallId).path("call");
        assertEquals(BASALT, simpleCall.path("providerId").asText());
        assertEquals(SIMPLE_MODEL, simpleCall.path("model").asText());
        assertEquals(SIMPLE_MODEL, simpleCall.path("request").path("model").asText());
        assertEquals("routed", simpleCall.path("routing").path("status").asText());
        assertEquals("builtin:complexity", simpleCall.path("routing").path("router").asText());
        assertEquals("simple", simpleCall.path("routing").path("complexity").asText());
        JsonNode simpleEvents = get("/api/v1/execution/events?callId=" + simpleCallId);
        assertEquals(2, simpleEvents.path("events").size(), simpleEvents.toString());
        for (JsonNode event : simpleEvents.path("events")) {
            JsonNode payload = event.path("payload");
            assertEquals(BASALT, payload.path("providerId").asText());
            assertEquals(SIMPLE_MODEL, payload.path("model").asText());
            assertEquals("routed", payload.path("routing").path("status").asText());
            assertEquals("builtin:complexity", payload.path("routing").path("router").asText());
            assertEquals("simple", payload.path("routing").path("complexity").asText());
            assertEquals(SIMPLE_MODEL, payload.path("routing").path("selectedModel").asText());
        }
        assertTrue(simpleEvents.path("events").get(1).path("payload").path("tokenLedgerRecorded").asBoolean());
        assertNoPromptLeak(simpleEvents, "今天天气");

        // Complex request (keyword) with default target Qwen4-35B-A3B -> strongest candidate Qwen3.8-Flash-Next.
        HttpResponse<String> complexAnswer = autoChat(BASALT, SIMPLE_MODEL, List.of(question("请证明勾股定理")), Map.of());
        assertEquals(200, complexAnswer.statusCode(), complexAnswer.body());
        JsonNode complexResult = MAPPER.readTree(complexAnswer.body());
        assertEquals("basalt:" + COMPLEX_MODEL, complexResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals(12, complexResult.path("usage").path("totalTokens").asInt());
        JsonNode complexRoute = complexResult.path("routing");
        assertEquals("routed", complexRoute.path("status").asText());
        assertEquals("builtin:complexity", complexRoute.path("router").asText());
        assertEquals("complex", complexRoute.path("complexity").asText());
        assertEquals("keyword: 证明", complexRoute.path("complexityReason").asText());
        assertEquals(SIMPLE_MODEL, complexRoute.path("requestedModel").asText());
        assertEquals(SIMPLE_MODEL, complexRoute.path("defaultModel").asText());
        assertEquals(COMPLEX_MODEL, complexRoute.path("selectedModel").asText());
        assertTrue(complexRoute.path("changed").asBoolean());
        assertTrue(complexRoute.path("reason").asText().contains("builtin-complexity: complex -> basalt-local/" + COMPLEX_MODEL));
        assertTrue(complexRoute.path("reason").asText().contains("performanceStars=9"));
        JsonNode complexCall = get("/api/v1/model-calls/" + complexResult.path("callId").asText()).path("call");
        assertEquals(BASALT, complexCall.path("providerId").asText());
        assertEquals(COMPLEX_MODEL, complexCall.path("model").asText());
        assertEquals(COMPLEX_MODEL, complexCall.path("request").path("model").asText());
        JsonNode complexEvents = get("/api/v1/execution/events?callId=" + complexResult.path("callId").asText());
        assertEquals(2, complexEvents.path("events").size(), complexEvents.toString());
        assertEquals("complex", complexEvents.path("events").get(1).path("payload").path("routing").path("complexity").asText());
        assertEquals(COMPLEX_MODEL, complexEvents.path("events").get(1).path("payload").path("routing").path("selectedModel").asText());
        assertNoPromptLeak(complexEvents, "勾股定理");

        // Chosen tier already equals the default target -> unchanged (still routed by the built-in policy).
        HttpResponse<String> simpleDefaultAnswer = autoChat(BASALT, SIMPLE_MODEL, List.of(question("hello")), Map.of());
        assertEquals(200, simpleDefaultAnswer.statusCode(), simpleDefaultAnswer.body());
        JsonNode simpleDefault = MAPPER.readTree(simpleDefaultAnswer.body());
        assertEquals("basalt:" + SIMPLE_MODEL, simpleDefault.path("response").path("choices").get(0).path("content").asText());
        assertEquals("unchanged", simpleDefault.path("routing").path("status").asText());
        assertEquals("builtin:complexity", simpleDefault.path("routing").path("router").asText());
        assertFalse(simpleDefault.path("routing").path("changed").asBoolean());
        assertEquals(SIMPLE_MODEL, simpleDefault.path("routing").path("selectedModel").asText());

        HttpResponse<String> complexDefaultAnswer = autoChat(BASALT, COMPLEX_MODEL, List.of(question("请分析并设计一个方案")), Map.of());
        assertEquals(200, complexDefaultAnswer.statusCode(), complexDefaultAnswer.body());
        JsonNode complexDefault = MAPPER.readTree(complexDefaultAnswer.body());
        assertEquals("basalt:" + COMPLEX_MODEL, complexDefault.path("response").path("choices").get(0).path("content").asText());
        assertEquals("unchanged", complexDefault.path("routing").path("status").asText());
        assertEquals("builtin:complexity", complexDefault.path("routing").path("router").asText());
        assertFalse(complexDefault.path("routing").path("changed").asBoolean());
        assertEquals("complex", complexDefault.path("routing").path("complexity").asText());
        assertEquals(COMPLEX_MODEL, complexDefault.path("routing").path("selectedModel").asText());

        // Ledger follows the actual model: 35B gained two simple calls, Flash gained two complex calls.
        JsonNode flashAfter = tokenSummary(BASALT, COMPLEX_MODEL);
        JsonNode simpleAfter = tokenSummary(BASALT, SIMPLE_MODEL);
        assertEquals(simpleBefore.path("requests").asInt() + 2, simpleAfter.path("requests").asInt(), simpleAfter.toString());
        assertEquals(simpleBefore.path("totalTokens").asInt() + 12, simpleAfter.path("totalTokens").asInt(), simpleAfter.toString());
        assertEquals(flashBefore.path("requests").asInt() + 2, flashAfter.path("requests").asInt(), flashAfter.toString());
        assertEquals(flashBefore.path("totalTokens").asInt() + 24, flashAfter.path("totalTokens").asInt(), flashAfter.toString());
    }

    @Test
    void autoComplexitySignalsAndRoutingThresholdsHotUpdate() throws Exception {
        Map<String, Object> toolsExtra = new LinkedHashMap<>();
        toolsExtra.put("tools", List.of(Map.of("type", "function", "function", Map.of("name", "dummy_tool", "parameters", Map.of("type", "object")))));
        HttpResponse<String> toolsAnswer = autoChat(BASALT, SIMPLE_MODEL, List.of(question("hi")), toolsExtra);
        assertEquals(200, toolsAnswer.statusCode(), toolsAnswer.body());
        JsonNode toolsResult = MAPPER.readTree(toolsAnswer.body());
        assertEquals("basalt:" + COMPLEX_MODEL, toolsResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals("routed", toolsResult.path("routing").path("status").asText());
        assertEquals("complex", toolsResult.path("routing").path("complexity").asText());
        assertEquals("tools present", toolsResult.path("routing").path("complexityReason").asText());
        assertEquals(COMPLEX_MODEL, toolsResult.path("routing").path("selectedModel").asText());

        Object imageMessages = List.of(Map.of("role", "user", "content", List.of(
                Map.of("type", "text", "text", "hi"),
                Map.of("type", "image_url", "image_url", Map.of("url", "data:image/png;base64,AAAA")))));
        HttpResponse<String> imageAnswer = autoChat(BASALT, SIMPLE_MODEL, imageMessages, Map.of());
        assertEquals(200, imageAnswer.statusCode(), imageAnswer.body());
        JsonNode imageResult = MAPPER.readTree(imageAnswer.body());
        assertEquals("basalt:" + COMPLEX_MODEL, imageResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals("complex", imageResult.path("routing").path("complexity").asText());
        assertEquals("image input present", imageResult.path("routing").path("complexityReason").asText());
        assertEquals(COMPLEX_MODEL, imageResult.path("routing").path("selectedModel").asText());
        JsonNode imageEvents = get("/api/v1/execution/events?callId=" + imageResult.path("callId").asText());
        assertNoPromptLeak(imageEvents, "base64");

        List<Map<String, Object>> sevenMessages = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            sevenMessages.add(question("hi"));
        }
        HttpResponse<String> manyAnswer = autoChat(BASALT, SIMPLE_MODEL, sevenMessages, Map.of());
        assertEquals(200, manyAnswer.statusCode(), manyAnswer.body());
        JsonNode manyResult = MAPPER.readTree(manyAnswer.body());
        assertEquals("complex", manyResult.path("routing").path("complexity").asText());
        assertEquals("messages 7 > maxSimpleMessages 6", manyResult.path("routing").path("complexityReason").asText());
        assertEquals(COMPLEX_MODEL, manyResult.path("routing").path("selectedModel").asText());

        HttpResponse<String> longAnswer = autoChat(BASALT, SIMPLE_MODEL, List.of(question("a".repeat(2001))), Map.of());
        assertEquals(200, longAnswer.statusCode(), longAnswer.body());
        JsonNode longResult = MAPPER.readTree(longAnswer.body());
        assertEquals("complex", longResult.path("routing").path("complexity").asText());
        assertEquals("textChars 2001 > maxSimpleChars 2000", longResult.path("routing").path("complexityReason").asText());
        assertEquals(COMPLEX_MODEL, longResult.path("routing").path("selectedModel").asText());

        Map<String, Object> updated = new LinkedHashMap<>();
        updated.put("maxSimpleChars", 10);
        updated.put("maxSimpleMessages", 3);
        updated.put("complexKeywords", List.of());
        HttpResponse<String> updatedResponse = put("/api/v1/routing", updated);
        assertEquals(200, updatedResponse.statusCode(), updatedResponse.body());
        JsonNode updatedConfig = MAPPER.readTree(updatedResponse.body());
        assertEquals(10, updatedConfig.path("builtinRouter").path("maxSimpleChars").asInt());
        assertEquals(0, updatedConfig.path("builtinRouter").path("complexKeywords").size());

        // Keyword "请证明" cleared and 3 chars <= 10 -> simple -> Flash default routed to Qwen4-35B-A3B.
        HttpResponse<String> shortAnswer = autoChat(BASALT, COMPLEX_MODEL, List.of(question("请证明")), Map.of());
        assertEquals(200, shortAnswer.statusCode(), shortAnswer.body());
        JsonNode shortResult = MAPPER.readTree(shortAnswer.body());
        assertEquals("basalt:" + SIMPLE_MODEL, shortResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals("routed", shortResult.path("routing").path("status").asText());
        assertEquals("simple", shortResult.path("routing").path("complexity").asText());
        assertEquals(SIMPLE_MODEL, shortResult.path("routing").path("selectedModel").asText());

        // 11 chars > updated maxSimpleChars 10 -> complex -> Flash default unchanged.
        HttpResponse<String> elevenAnswer = autoChat(BASALT, COMPLEX_MODEL, List.of(question("hello world")), Map.of());
        assertEquals(200, elevenAnswer.statusCode(), elevenAnswer.body());
        JsonNode elevenResult = MAPPER.readTree(elevenAnswer.body());
        assertEquals("basalt:" + COMPLEX_MODEL, elevenResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals("unchanged", elevenResult.path("routing").path("status").asText());
        assertEquals("complex", elevenResult.path("routing").path("complexity").asText());
        assertEquals("textChars 11 > maxSimpleChars 10", elevenResult.path("routing").path("complexityReason").asText());

        for (Map<String, Object> invalid : List.of(
                Map.<String, Object>of("maxSimpleChars", 0),
                Map.<String, Object>of("maxSimpleMessages", 0),
                Map.<String, Object>of("enabled", "true"),
                Map.<String, Object>of("unknownKey", true),
                Map.<String, Object>of("providerId", BASALT))) {
            HttpResponse<String> rejected = put("/api/v1/routing", invalid);
            assertEquals(400, rejected.statusCode(), invalid + " -> " + rejected.body());
            assertEquals("ROUTING_CONFIG_INVALID", MAPPER.readTree(rejected.body()).path("error").path("code").asText());
        }
        assertEquals(10, get("/api/v1/routing").path("builtinRouter").path("maxSimpleChars").asInt(),
                "invalid updates must keep the previous valid config");
    }

    @Test
    void modelStarsAreUserEditableAndDriveAutoRouting() throws Exception {
        Map<String, Object> flash = new LinkedHashMap<>();
        flash.put("modelId", COMPLEX_MODEL);
        flash.put("costStars", 1);
        flash.put("performanceStars", 2);
        HttpResponse<String> flashSaved = put("/api/v1/models/providers/" + BASALT + "/model-preferences", flash);
        assertEquals(200, flashSaved.statusCode(), flashSaved.body());
        JsonNode flashModel = MAPPER.readTree(flashSaved.body()).path("model");
        assertEquals(1, flashModel.path("costStars").asInt());
        assertEquals(2, flashModel.path("performanceStars").asInt());
        assertEquals("manual", flashModel.path("costStarsSource").asText());
        assertEquals("manual", flashModel.path("performanceStarsSource").asText());

        Map<String, Object> simple = new LinkedHashMap<>();
        simple.put("modelId", SIMPLE_MODEL);
        simple.put("costStars", 9);
        simple.put("performanceStars", 10);
        assertEquals(200, put("/api/v1/models/providers/" + BASALT + "/model-preferences", simple).statusCode());
        JsonNode overview = get("/api/v1/models");
        assertEquals(1, stars(provider(overview, BASALT), COMPLEX_MODEL, "costStars"));
        assertEquals(2, stars(provider(overview, BASALT), COMPLEX_MODEL, "performanceStars"));
        assertEquals("manual", model(overview, BASALT, COMPLEX_MODEL).path("costStarsSource").asText());
        assertEquals(9, stars(provider(overview, BASALT), SIMPLE_MODEL, "costStars"));
        assertEquals(10, stars(provider(overview, BASALT), SIMPLE_MODEL, "performanceStars"));
        assertEquals("manual", model(overview, BASALT, SIMPLE_MODEL).path("performanceStarsSource").asText());

        // Swapped ratings: simple -> Flash (cost 1), complex -> Qwen4-35B-A3B (performance 10).
        HttpResponse<String> simpleAnswer = autoChat(BASALT, SIMPLE_MODEL, List.of(question("hello")), Map.of());
        assertEquals(200, simpleAnswer.statusCode(), simpleAnswer.body());
        JsonNode simpleResult = MAPPER.readTree(simpleAnswer.body());
        assertEquals("basalt:" + COMPLEX_MODEL, simpleResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals("routed", simpleResult.path("routing").path("status").asText());
        assertEquals("simple", simpleResult.path("routing").path("complexity").asText());
        assertEquals(COMPLEX_MODEL, simpleResult.path("routing").path("selectedModel").asText());
        assertTrue(simpleResult.path("routing").path("reason").asText().contains("costStars=1"), simpleResult.path("routing").toString());

        HttpResponse<String> complexAnswer = autoChat(BASALT, COMPLEX_MODEL, List.of(question("请证明")), Map.of());
        assertEquals(200, complexAnswer.statusCode(), complexAnswer.body());
        JsonNode complexResult = MAPPER.readTree(complexAnswer.body());
        assertEquals("basalt:" + SIMPLE_MODEL, complexResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals("routed", complexResult.path("routing").path("status").asText());
        assertEquals("complex", complexResult.path("routing").path("complexity").asText());
        assertEquals(SIMPLE_MODEL, complexResult.path("routing").path("selectedModel").asText());
        assertTrue(complexResult.path("routing").path("reason").asText().contains("performanceStars=10"), complexResult.path("routing").toString());

        for (Map<String, Object> invalid : List.of(
                Map.<String, Object>of("modelId", SIMPLE_MODEL, "costStars", 0),
                Map.<String, Object>of("modelId", SIMPLE_MODEL, "costStars", 11),
                Map.<String, Object>of("modelId", SIMPLE_MODEL, "performanceStars", 5.5),
                Map.<String, Object>of("modelId", SIMPLE_MODEL, "costStars", "abc"))) {
            HttpResponse<String> rejected = put("/api/v1/models/providers/" + BASALT + "/model-preferences", invalid);
            assertEquals(400, rejected.statusCode(), invalid + " -> " + rejected.body());
            assertEquals("MODEL_CONFIG_INVALID", MAPPER.readTree(rejected.body()).path("error").path("code").asText());
        }
        JsonNode unchanged = get("/api/v1/models");
        assertEquals(9, stars(provider(unchanged, BASALT), SIMPLE_MODEL, "costStars"));
        assertEquals(10, stars(provider(unchanged, BASALT), SIMPLE_MODEL, "performanceStars"));

        // Clearing manual stars restores the all-5/5 defaults; ties keep the default target, never a random reroute.
        Map<String, Object> clearFlash = new LinkedHashMap<>();
        clearFlash.put("modelId", COMPLEX_MODEL);
        clearFlash.put("costStars", null);
        clearFlash.put("performanceStars", null);
        HttpResponse<String> clearedFlash = put("/api/v1/models/providers/" + BASALT + "/model-preferences", clearFlash);
        assertEquals(200, clearedFlash.statusCode(), clearedFlash.body());
        JsonNode clearedFlashModel = MAPPER.readTree(clearedFlash.body()).path("model");
        assertEquals(5, clearedFlashModel.path("costStars").asInt());
        assertEquals(5, clearedFlashModel.path("performanceStars").asInt());
        assertEquals("default", clearedFlashModel.path("costStarsSource").asText());
        assertEquals("default", clearedFlashModel.path("performanceStarsSource").asText());

        Map<String, Object> clearSimple = new LinkedHashMap<>();
        clearSimple.put("modelId", SIMPLE_MODEL);
        clearSimple.put("costStars", null);
        clearSimple.put("performanceStars", null);
        JsonNode clearedSimple = MAPPER.readTree(put("/api/v1/models/providers/" + BASALT + "/model-preferences", clearSimple).body()).path("model");
        assertEquals(5, clearedSimple.path("costStars").asInt());
        assertEquals(5, clearedSimple.path("performanceStars").asInt());
        assertEquals("default", clearedSimple.path("costStarsSource").asText());

        HttpResponse<String> tieAnswer = autoChat(BASALT, COMPLEX_MODEL, List.of(question("hello")), Map.of());
        assertEquals(200, tieAnswer.statusCode(), tieAnswer.body());
        JsonNode tie = MAPPER.readTree(tieAnswer.body());
        assertEquals("basalt:" + COMPLEX_MODEL, tie.path("response").path("choices").get(0).path("content").asText());
        assertEquals("unchanged", tie.path("routing").path("status").asText());
        assertFalse(tie.path("routing").path("changed").asBoolean());
        assertEquals(COMPLEX_MODEL, tie.path("routing").path("selectedModel").asText());
        assertEquals("simple", tie.path("routing").path("complexity").asText());

        HttpResponse<String> tieComplex = autoChat(BASALT, SIMPLE_MODEL, List.of(question("请证明")), Map.of());
        assertEquals(200, tieComplex.statusCode(), tieComplex.body());
        JsonNode tieComplexResult = MAPPER.readTree(tieComplex.body());
        assertEquals("basalt:" + SIMPLE_MODEL, tieComplexResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals("unchanged", tieComplexResult.path("routing").path("status").asText());
        assertFalse(tieComplexResult.path("routing").path("changed").asBoolean());
        assertEquals(SIMPLE_MODEL, tieComplexResult.path("routing").path("selectedModel").asText());
    }

    @Test
    void routerPluginReplacesBuiltinForAutoCallsAndRecordsShapeOnlyRequest() throws Exception {
        configureAuxSources();
        JsonNode localBefore = tokenSummary(LOCAL, LOCAL_MODEL);
        JsonNode remoteBefore = tokenSummary(REMOTE, REMOTE_MODEL);
        installRouter(ROUTER_ID, RouterOnlyPlugin.class);
        assertEquals(200, enableRouter(ROUTER_ID, targetConfig(LOCAL, LOCAL_MODEL, "fixture simple -> local")).statusCode());
        JsonNode active = get("/api/v1/routing").path("activePluginRouter");
        assertEquals("fixture.router", active.path("name").asText());
        assertEquals(ROUTER_ID, active.path("owner").asText());
        assertEquals(ROUTER_VERSION, active.path("pluginVersion").asText());
        assertEquals(ROUTER_SOURCE, active.path("source").asText());
        JsonNode plugin = null;
        for (JsonNode item : get("/api/v1/plugins").path("plugins")) {
            if (ROUTER_ID.equals(item.path("id").asText())) {
                plugin = item;
            }
        }
        assertNotNull(plugin);
        assertEquals(ROUTER_VERSION, plugin.path("activeVersion").asText());
        assertEquals("fixture.router", plugin.path("versions").get(0).path("routers").get(0).asText());

        HttpResponse<String> answer = autoChat(REMOTE, REMOTE_MODEL, List.of(question("simple local prompt")), Map.of());
        assertEquals(200, answer.statusCode(), answer.body());
        JsonNode result = MAPPER.readTree(answer.body());
        assertEquals("local:" + LOCAL_MODEL, result.path("response").path("choices").get(0).path("content").asText());
        assertEquals(6, result.path("usage").path("totalTokens").asInt());
        JsonNode routing = result.path("routing");
        assertEquals("routed", routing.path("status").asText());
        assertEquals(ROUTER_SOURCE, routing.path("router").asText());
        assertEquals("simple", routing.path("complexity").asText());
        assertEquals(REMOTE, routing.path("requestedProviderId").asText());
        assertEquals(REMOTE_MODEL, routing.path("requestedModel").asText());
        assertEquals(REMOTE, routing.path("defaultProviderId").asText());
        assertEquals(REMOTE_MODEL, routing.path("defaultModel").asText());
        assertEquals(LOCAL, routing.path("selectedProviderId").asText());
        assertEquals(LOCAL_MODEL, routing.path("selectedModel").asText());
        assertTrue(routing.path("changed").asBoolean());
        assertEquals("fixture simple -> local", routing.path("reason").asText());
        assertTrue(routing.path("fallbackReason").isNull());

        JsonNode call = get("/api/v1/model-calls/" + result.path("callId").asText()).path("call");
        assertEquals(LOCAL, call.path("providerId").asText());
        assertEquals(LOCAL_MODEL, call.path("model").asText());
        assertEquals(LOCAL_MODEL, call.path("request").path("model").asText());
        assertEquals("routed", call.path("routing").path("status").asText());
        assertEquals(ROUTER_SOURCE, call.path("routing").path("router").asText());
        assertEquals(REMOTE, call.path("routing").path("requestedProviderId").asText());
        JsonNode events = get("/api/v1/execution/events?callId=" + result.path("callId").asText());
        assertEquals(2, events.path("events").size(), events.toString());
        for (JsonNode event : events.path("events")) {
            JsonNode payload = event.path("payload");
            assertEquals(LOCAL, payload.path("providerId").asText());
            assertEquals(LOCAL_MODEL, payload.path("model").asText());
            assertEquals("routed", payload.path("routing").path("status").asText());
            assertEquals(ROUTER_SOURCE, payload.path("routing").path("router").asText());
            assertEquals("simple", payload.path("routing").path("complexity").asText());
            assertEquals(LOCAL, payload.path("routing").path("selectedProviderId").asText());
        }
        assertTrue(events.path("events").get(1).path("payload").path("tokenLedgerRecorded").asBoolean());
        assertNoPromptLeak(events, "simple local prompt");
        JsonNode localAfter = tokenSummary(LOCAL, LOCAL_MODEL);
        JsonNode remoteAfter = tokenSummary(REMOTE, REMOTE_MODEL);
        assertEquals(localBefore.path("requests").asInt() + 1, localAfter.path("requests").asInt());
        assertEquals(localBefore.path("totalTokens").asInt() + 6, localAfter.path("totalTokens").asInt());
        assertEquals(remoteBefore.path("requests").asInt(), remoteAfter.path("requests").asInt());

        // Same-version hot config: valid decision equal to the default is recorded as unchanged.
        assertEquals(200, enableRouter(ROUTER_ID, targetConfig(REMOTE, REMOTE_MODEL, "fixture keeps requested target")).statusCode());
        HttpResponse<String> keepAnswer = autoChat(REMOTE, REMOTE_MODEL, List.of(question("keep default prompt")), Map.of());
        assertEquals(200, keepAnswer.statusCode(), keepAnswer.body());
        JsonNode keep = MAPPER.readTree(keepAnswer.body());
        assertEquals("remote:" + REMOTE_MODEL, keep.path("response").path("choices").get(0).path("content").asText());
        assertEquals("unchanged", keep.path("routing").path("status").asText());
        assertEquals(ROUTER_SOURCE, keep.path("routing").path("router").asText());
        assertFalse(keep.path("routing").path("changed").asBoolean());
        assertEquals(REMOTE, keep.path("routing").path("selectedProviderId").asText());
        assertEquals(REMOTE_MODEL, keep.path("routing").path("selectedModel").asText());
        assertEquals("fixture keeps requested target", keep.path("routing").path("reason").asText());
        JsonNode keepCall = get("/api/v1/model-calls/" + keep.path("callId").asText()).path("call");
        assertEquals(REMOTE, keepCall.path("providerId").asText());
        assertEquals("unchanged", keepCall.path("routing").path("status").asText());

        // Echo mode proves what the router receives: shape metadata, complexity hint, candidates and default target
        // only — never prompt text, image data URLs, tool arguments or credentials.
        assertEquals(200, enableRouter(ROUTER_ID, failureConfig("echo")).statusCode());
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("tools", List.of(Map.of("type", "function", "function", Map.of("name", "dummy_tool", "parameters", Map.of("type", "object")))));
        Object messages = List.of(
                Map.of("role", "system", "content", "sys"),
                Map.of("role", "user", "content", List.of(
                        Map.of("type", "text", "text", "hello"),
                        Map.of("type", "image_url", "image_url", Map.of("url", "data:image/png;base64,AAAA")))));
        HttpResponse<String> echoAnswer = autoChat(REMOTE, REMOTE_MODEL, messages, extra);
        assertEquals(200, echoAnswer.statusCode(), echoAnswer.body());
        JsonNode echo = MAPPER.readTree(echoAnswer.body());
        assertEquals("unchanged", echo.path("routing").path("status").asText());
        assertEquals("complex", echo.path("routing").path("complexity").asText());
        String shape = echo.path("routing").path("reason").asText();
        assertEquals("shape:messages=2 images=1 chars=8 tools=true complexity=complex candidates=4 requestedProvider=route-remote requestedModel=remote-default default=route-remote/remote-default", shape);
        assertFalse(shape.contains("hello"), shape);
        assertFalse(shape.contains("base64"), shape);
        JsonNode echoCall = get("/api/v1/model-calls/" + echo.path("callId").asText()).path("call");
        assertEquals(shape, echoCall.path("routing").path("reason").asText());
        JsonNode echoEvents = get("/api/v1/execution/events?callId=" + echo.path("callId").asText());
        assertFalse(echoEvents.toString().contains("base64,AAAA"), "image data URL must not enter O0 events");
        assertFalse(echoEvents.toString().contains("hello"), "prompt content must not enter O0 events");
    }

    @Test
    void routerPluginFailuresTimeoutsAndInvalidTargetsFallBackToBuiltinComplexityDecision() throws Exception {
        JsonNode simpleBefore = tokenSummary(BASALT, SIMPLE_MODEL);
        installRouter(ROUTER_ID, RouterOnlyPlugin.class);
        Map<String, String> expectedReasons = new LinkedHashMap<>();
        expectedReasons.put("throw", "fixture router failure");
        expectedReasons.put("slow", "plugin timeout");
        expectedReasons.put("invalid", "router selected unavailable target: missing-provider/missing-model");
        expectedReasons.put("null", "plugin returned null decision");
        for (Map.Entry<String, String> entry : expectedReasons.entrySet()) {
            String mode = entry.getKey();
            assertEquals(200, enableRouter(ROUTER_ID, failureConfig(mode)).statusCode());
            long started = System.nanoTime();
            HttpResponse<String> answer = autoChat(BASALT, COMPLEX_MODEL, List.of(question("fallback prompt " + mode)), Map.of());
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            assertEquals(200, answer.statusCode(), answer.body());
            JsonNode result = MAPPER.readTree(answer.body());
            assertEquals("basalt:" + SIMPLE_MODEL, result.path("response").path("choices").get(0).path("content").asText(), mode);
            assertEquals(6, result.path("usage").path("totalTokens").asInt(), mode);
            JsonNode routing = result.path("routing");
            assertEquals("fallback", routing.path("status").asText(), mode);
            assertEquals(ROUTER_SOURCE, routing.path("router").asText(), mode);
            assertEquals("simple", routing.path("complexity").asText(), mode);
            assertEquals(COMPLEX_MODEL, routing.path("requestedModel").asText(), mode);
            assertEquals(COMPLEX_MODEL, routing.path("defaultModel").asText(), mode);
            assertEquals(BASALT, routing.path("selectedProviderId").asText(), mode);
            assertEquals(SIMPLE_MODEL, routing.path("selectedModel").asText(), mode);
            assertTrue(routing.path("changed").asBoolean(), mode);
            assertTrue(routing.path("reason").asText().contains("builtin-complexity: simple -> basalt-local/" + SIMPLE_MODEL), mode + " -> " + routing);
            assertTrue(routing.path("fallbackReason").asText().contains(entry.getValue()), mode + " -> " + routing);

            JsonNode call = get("/api/v1/model-calls/" + result.path("callId").asText()).path("call");
            assertEquals("succeeded", call.path("status").asText(), mode);
            assertEquals(BASALT, call.path("providerId").asText(), mode);
            assertEquals(SIMPLE_MODEL, call.path("model").asText(), mode);
            assertEquals("fallback", call.path("routing").path("status").asText(), mode);
            assertTrue(call.path("routing").path("fallbackReason").asText().contains(entry.getValue()), mode);
            JsonNode events = get("/api/v1/execution/events?callId=" + result.path("callId").asText());
            assertEquals(2, events.path("events").size(), mode);
            for (JsonNode event : events.path("events")) {
                assertEquals("fallback", event.path("payload").path("routing").path("status").asText(), mode);
                assertEquals(ROUTER_SOURCE, event.path("payload").path("routing").path("router").asText(), mode);
                assertEquals(SIMPLE_MODEL, event.path("payload").path("routing").path("selectedModel").asText(), mode);
            }
            if ("slow".equals(mode)) {
                assertTrue(elapsedMs >= 900, "timeout fallback should wait for the 1000ms timeout, elapsed=" + elapsedMs);
            }
        }
        JsonNode simpleAfter = tokenSummary(BASALT, SIMPLE_MODEL);
        assertEquals(simpleBefore.path("requests").asInt() + 4, simpleAfter.path("requests").asInt(), simpleAfter.toString());
        assertEquals(simpleBefore.path("totalTokens").asInt() + 24, simpleAfter.path("totalTokens").asInt(), simpleAfter.toString());

        // Hot-recover without restart: next Auto call is decided by the plugin again.
        assertEquals(200, enableRouter(ROUTER_ID, targetConfig(BASALT, SIMPLE_MODEL, "fixture simple -> 35B")).statusCode());
        HttpResponse<String> recovered = autoChat(BASALT, COMPLEX_MODEL, List.of(question("recovered prompt")), Map.of());
        assertEquals(200, recovered.statusCode(), recovered.body());
        JsonNode recoveredResult = MAPPER.readTree(recovered.body());
        assertEquals("basalt:" + SIMPLE_MODEL, recoveredResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals("routed", recoveredResult.path("routing").path("status").asText());
        assertEquals(ROUTER_SOURCE, recoveredResult.path("routing").path("router").asText());
        assertEquals("fixture simple -> 35B", recoveredResult.path("routing").path("reason").asText());
    }

    @Test
    void routerSlotIsSingleActiveAndDisablingPluginRestoresBuiltinAutoRouting() throws Exception {
        installRouter(ROUTER_ID, RouterOnlyPlugin.class);
        assertEquals(200, enableRouter(ROUTER_ID, targetConfig(BASALT, SIMPLE_MODEL, "fixture -> 35B")).statusCode());
        String second = "com.example.router.second";
        installRouter(second, RouterOnlyPlugin.class);
        HttpResponse<String> occupied = enableRouter(second, targetConfig(BASALT, SIMPLE_MODEL, "second"));
        assertEquals(409, occupied.statusCode(), occupied.body());
        assertEquals("MODEL_ROUTER_OCCUPIED", MAPPER.readTree(occupied.body()).path("error").path("code").asText());
        assertEquals(ROUTER_ID, get("/api/v1/routing").path("activePluginRouter").path("owner").asText());
        HttpResponse<String> stillByPlugin = autoChat(BASALT, COMPLEX_MODEL, List.of(question("still by plugin")), Map.of());
        assertEquals(200, stillByPlugin.statusCode(), stillByPlugin.body());
        assertEquals(ROUTER_SOURCE, MAPPER.readTree(stillByPlugin.body()).path("routing").path("router").asText());

        assertEquals(200, post("/api/v1/plugins/" + ROUTER_ID + "/disable", null).statusCode());
        assertTrue(get("/api/v1/routing").path("activePluginRouter").isNull());
        HttpResponse<String> byBuiltin = autoChat(BASALT, COMPLEX_MODEL, List.of(question("after disable")), Map.of());
        assertEquals(200, byBuiltin.statusCode(), byBuiltin.body());
        JsonNode builtinResult = MAPPER.readTree(byBuiltin.body());
        assertEquals("basalt:" + SIMPLE_MODEL, builtinResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals("routed", builtinResult.path("routing").path("status").asText());
        assertEquals("builtin:complexity", builtinResult.path("routing").path("router").asText());
        assertEquals(SIMPLE_MODEL, builtinResult.path("routing").path("selectedModel").asText());

        assertEquals(200, enableRouter(second, targetConfig(BASALT, COMPLEX_MODEL, "fixture -> Flash")).statusCode());
        assertEquals(second, get("/api/v1/routing").path("activePluginRouter").path("owner").asText());
        HttpResponse<String> secondRoute = autoChat(BASALT, SIMPLE_MODEL, List.of(question("请证明")), Map.of());
        assertEquals(200, secondRoute.statusCode(), secondRoute.body());
        JsonNode secondResult = MAPPER.readTree(secondRoute.body());
        assertEquals("basalt:" + COMPLEX_MODEL, secondResult.path("response").path("choices").get(0).path("content").asText());
        assertEquals("routed", secondResult.path("routing").path("status").asText());
        assertEquals("plugin:" + second + "@" + ROUTER_VERSION + ":fixture.router", secondResult.path("routing").path("router").asText());

        String multi = "com.example.router.multi";
        installRouter(multi, MultiRouterPlugin.class);
        HttpResponse<String> invalid = enableRouter(multi, Map.of());
        assertEquals(400, invalid.statusCode(), invalid.body());
        assertEquals("MODEL_ROUTER_INVALID", MAPPER.readTree(invalid.body()).path("error").path("code").asText());
        assertEquals(second, get("/api/v1/routing").path("activePluginRouter").path("owner").asText());
    }

    @Test
    void streamingAutoCallUsesPluginTargetAndReturnsRoutingInResponseEvent() throws Exception {
        JsonNode flashBefore = tokenSummary(BASALT, COMPLEX_MODEL);
        installRouter(ROUTER_ID, RouterOnlyPlugin.class);
        assertEquals(200, enableRouter(ROUTER_ID, targetConfig(BASALT, COMPLEX_MODEL, "fixture simple -> Flash")).statusCode());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", REMOTE_MODEL);
        body.put("messages", List.of(question("stream routing prompt")));
        body.put("stream", true);
        body.put("routing", "auto");
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "text/event-stream");
        headers.put("X-Aether-Session-Id", "route-stream-session");
        headers.put("X-Aether-Feature", "chat");
        HttpResponse<String> response = send("POST", "/api/v1/models/chat?provider=" + BASALT, body, headers);
        assertEquals(200, response.statusCode(), response.body());
        String streamBody = response.body();
        assertTrue(streamBody.contains("event:start"), streamBody);
        assertTrue(streamBody.contains("basalt:" + COMPLEX_MODEL), streamBody);
        JsonNode responseEvent = sseEvent(streamBody, "response");
        assertNotNull(responseEvent, streamBody);
        assertEquals("routed", responseEvent.path("routing").path("status").asText(), responseEvent.toString());
        assertEquals(ROUTER_SOURCE, responseEvent.path("routing").path("router").asText());
        assertEquals("simple", responseEvent.path("routing").path("complexity").asText());
        assertEquals(BASALT, responseEvent.path("routing").path("defaultProviderId").asText());
        assertEquals(REMOTE_MODEL, responseEvent.path("routing").path("defaultModel").asText());
        assertEquals(COMPLEX_MODEL, responseEvent.path("routing").path("selectedModel").asText());
        assertEquals("basalt:" + COMPLEX_MODEL, responseEvent.path("response").path("choices").get(0).path("content").asText());
        assertEquals(12, responseEvent.path("usage").path("totalTokens").asInt());
        String callId = responseEvent.path("callId").asText();
        JsonNode call = get("/api/v1/model-calls/" + callId).path("call");
        assertEquals(BASALT, call.path("providerId").asText());
        assertEquals(COMPLEX_MODEL, call.path("model").asText());
        assertEquals(true, call.path("stream").asBoolean());
        assertEquals("chat", call.path("attribution").path("feature").asText());
        assertEquals("route-stream-session", call.path("attribution").path("sessionId").asText());
        assertEquals("routed", call.path("routing").path("status").asText());
        JsonNode events = get("/api/v1/execution/events?callId=" + callId);
        assertEquals(2, events.path("events").size(), events.toString());
        assertEquals("route-stream-session", events.path("events").get(0).path("sessionId").asText());
        assertEquals("routed", events.path("events").get(1).path("payload").path("routing").path("status").asText());
        JsonNode flashAfter = tokenSummary(BASALT, COMPLEX_MODEL);
        assertEquals(flashBefore.path("requests").asInt() + 1, flashAfter.path("requests").asInt());
        assertEquals(flashBefore.path("totalTokens").asInt() + 12, flashAfter.path("totalTokens").asInt());
    }

    @Test
    void disablingBuiltinAutoPolicyKeepsDefaultTargetWithDirectRouting() throws Exception {
        HttpResponse<String> disabled = put("/api/v1/routing", Map.of("enabled", false));
        assertEquals(200, disabled.statusCode(), disabled.body());
        JsonNode routing = MAPPER.readTree(disabled.body()).path("builtinRouter");
        assertEquals("builtin:single-source", routing.path("name").asText());
        assertEquals(false, routing.path("enabled").asBoolean());

        HttpResponse<String> answer = autoChat(BASALT, COMPLEX_MODEL, List.of(question("hello")), Map.of());
        assertEquals(200, answer.statusCode(), answer.body());
        JsonNode result = MAPPER.readTree(answer.body());
        assertEquals("basalt:" + COMPLEX_MODEL, result.path("response").path("choices").get(0).path("content").asText());
        assertEquals(12, result.path("usage").path("totalTokens").asInt());
        JsonNode route = result.path("routing");
        assertEquals("direct", route.path("status").asText());
        assertEquals("builtin:single-source", route.path("router").asText());
        assertEquals("simple", route.path("complexity").asText());
        assertEquals(COMPLEX_MODEL, route.path("selectedModel").asText());
        assertFalse(route.path("changed").asBoolean());
        assertTrue(route.path("reason").isNull());
        assertTrue(route.path("fallbackReason").isNull());
        JsonNode call = get("/api/v1/model-calls/" + result.path("callId").asText()).path("call");
        assertEquals("direct", call.path("routing").path("status").asText());
        JsonNode events = get("/api/v1/execution/events?callId=" + result.path("callId").asText());
        assertEquals("direct", events.path("events").get(1).path("payload").path("routing").path("status").asText());
    }

    private static JsonNode sseEvent(String body, String name) {
        for (String block : body.split("\\r?\\n\\r?\\n")) {
            String event = null;
            List<String> data = new ArrayList<>();
            for (String line : block.split("\\r?\\n")) {
                if (line.startsWith("event:")) {
                    event = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    data.add(line.substring(5).trim());
                }
            }
            if (name.equals(event) && !data.isEmpty()) {
                return MAPPER.readTree(String.join("\n", data));
            }
        }
        return null;
    }
}
