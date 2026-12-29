package com.zhiyong.HuJing.AetherEvolve.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProviderDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRequest;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelResponse;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelStreamListener;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.CancellationToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ModelApiIntegrationTest {
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private static final Path WORK_ROOT = createWorkRoot();
    private static final HttpServer STUB = startStub();
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @Value("${local.server.port}")
    private int port;
    @Autowired
    private ModelProviderRegistry registry;
    private String token;

    private static Path createWorkRoot() {
        try {
            return Files.createTempDirectory("aether-model-integration-").toAbsolutePath().normalize();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("aether.work-root", () -> WORK_ROOT.toString());
    }

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/models", exchange -> respondJson(exchange, 200, "{\"object\":\"list\",\"data\":[{\"id\":\"stub-vision\",\"object\":\"model\",\"owned_by\":\"stub\",\"status\":{\"value\":\"loaded\"},\"architecture\":{\"input_modalities\":[\"text\",\"image\"]},\"context_length\":2048,\"reasoning\":{\"supported_efforts\":[\"none\",\"high\"],\"default_effort\":\"none\"}}]}"));
            server.createContext("/v1/chat/completions", ModelApiIntegrationTest::chat);
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void respondJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] out = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, out.length);
        exchange.getResponseBody().write(out);
        exchange.close();
    }

    private static void chat(HttpExchange exchange) throws IOException {
        JsonNode body = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
        String model = body.path("model").asText();
        String text = body.path("messages").toString();
        boolean stream = body.path("stream").asBoolean(false);
        if ("error-model".equals(model)) {
            respondJson(exchange, 401, "{\"error\":{\"message\":\"bad upstream key\",\"type\":\"authentication_error\",\"code\":\"invalid_api_key\"}}");
            return;
        }
        if (!stream) {
            String content = text.contains("image_url") ? "vision-ok" : text.contains("call-tool") ? "tool-ok" : "stub-ok";
            String tool = text.contains("call-tool") ? ",\"tool_calls\":[{\"id\":\"call_stub\",\"type\":\"function\",\"function\":{\"name\":\"get_weather\",\"arguments\":\"{\\\"city\\\":\\\"Shanghai\\\"}\"}}]" : "";
            String finish = text.contains("call-tool") ? "tool_calls" : "stop";
            respondJson(exchange, 200, "{\"id\":\"chatcmpl-api\",\"model\":\"stub-vision\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"" + content + "\"" + tool + "},\"finish_reason\":\"" + finish + "\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":2,\"total_tokens\":12,\"prompt_tokens_details\":{\"cached_tokens\":3},\"completion_tokens_details\":{\"reasoning_tokens\":1}}}");
            return;
        }
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        try (var out = exchange.getResponseBody()) {
            write(out, "data: {\"id\":\"stream-api\",\"model\":\"stub-vision\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"stub \"},\"finish_reason\":null}]}\n\n");
            write(out, "data: {\"id\":\"stream-api\",\"model\":\"stub-vision\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"stream\"},\"finish_reason\":\"stop\"}]}\n\n");
            write(out, "data: {\"id\":\"stream-api\",\"model\":\"stub-vision\",\"choices\":[],\"usage\":{\"prompt_tokens\":8,\"completion_tokens\":2,\"total_tokens\":10}}\n\n");
            write(out, "data: [DONE]\n\n");
        } catch (IOException ignored) {
        }
        exchange.close();
    }

    private static void write(java.io.OutputStream output, String text) throws IOException {
        output.write(text.getBytes(StandardCharsets.UTF_8));
        output.flush();
    }

    @BeforeEach
    void login() throws Exception {
        HttpResponse<String> response = send("POST", "/api/v1/auth/login", Map.of("username", "AetherEvolve", "password", "123456"));
        assertEquals(200, response.statusCode());
        token = MAPPER.readTree(response.body()).path("accessToken").asText();
    }

    private HttpResponse<String> send(String method, String path, Object body) throws Exception {
        return sendWithHeaders(method, path, body, Map.of());
    }

    private HttpResponse<String> sendWithHeaders(String method, String path, Object body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        headers.forEach(builder::header);
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void plaintextConfigBuiltInBasaltAndCustomOpenAiSourceWorkEndToEnd() throws Exception {
        JsonNode overview = MAPPER.readTree(send("GET", "/api/v1/models", null).body());
        JsonNode basalt = overview.path("providers").get(0);
        assertEquals("basalt-local", basalt.path("id").asText());
        assertEquals("http://192.168.88.1:18080/v1", basalt.path("baseUrl").asText());
        assertEquals("http://127.0.0.1:18080/v1", basalt.path("fallbackBaseUrls").get(0).asText());
        assertEquals("basalt-local", basalt.path("apiKey").asText());
        assertTrue(basalt.path("builtIn").asBoolean());

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("id", "stub-src");
        config.put("displayName", "Stub OpenAI");
        config.put("type", "openai-compatible");
        config.put("baseUrl", "http://127.0.0.1:" + STUB.getAddress().getPort() + "/v1");
        config.put("apiKey", "sk-plain-test");
        config.put("timeoutMs", 5000);
        HttpResponse<String> created = send("POST", "/api/v1/models/providers", config);
        assertEquals(200, created.statusCode(), created.body());
        assertEquals("sk-plain-test", MAPPER.readTree(created.body()).path("source").path("apiKey").asText());
        assertTrue(Files.readString(WORK_ROOT.resolve(".aether/models/providers.json")).contains("\"apiKey\" : \"sk-plain-test\""));

        HttpResponse<String> discovered = send("POST", "/api/v1/models/providers/stub-src/discover?refresh=true", null);
        assertEquals(200, discovered.statusCode(), discovered.body());
        JsonNode model = MAPPER.readTree(discovered.body()).path("source").path("models").get(0);
        assertEquals("stub-vision", model.path("id").asText());
        assertEquals(2048, model.path("contextLength").asInt());
        assertEquals("image", model.path("inputModalities").get(1).asText());

        Map<String, Object> chat = new LinkedHashMap<>();
        chat.put("model", "stub-vision");
        chat.put("messages", List.of(Map.of("role", "user", "content", "hello")));
        chat.put("max_tokens", 32);
        chat.put("temperature", 0);
        HttpResponse<String> answer = send("POST", "/api/v1/models/chat?provider=stub-src", chat);
        assertEquals(200, answer.statusCode(), answer.body());
        JsonNode result = MAPPER.readTree(answer.body());
        String callId = result.path("callId").asText();
        assertTrue(callId.startsWith("mc-"));
        assertEquals("stub-ok", result.path("response").path("choices").get(0).path("content").asText());
        assertEquals(12, result.path("usage").path("totalTokens").asInt());
        assertEquals(3, result.path("usage").path("cachedPromptTokens").asInt());

        JsonNode record = MAPPER.readTree(send("GET", "/api/v1/model-calls/" + callId, null).body()).path("call");
        assertEquals("succeeded", record.path("status").asText());
        assertEquals("stub-src", record.path("providerId").asText());
        assertEquals("hello", record.path("request").path("messages").get(0).path("content").asText());
        assertEquals("stub-ok", record.path("response").path("choices").get(0).path("content").asText());
        assertEquals(12, record.path("usage").path("totalTokens").asInt());

        Map<String, Object> vision = new LinkedHashMap<>();
        vision.put("model", "stub-vision");
        vision.put("messages", List.of(Map.of("role", "user", "content", List.of(Map.of("type", "text", "text", "see image"), Map.of("type", "image_url", "image_url", Map.of("url", "data:image/png;base64,AAAA"))))));
        HttpResponse<String> visionAnswer = send("POST", "/api/v1/models/chat?provider=stub-src", vision);
        assertEquals(200, visionAnswer.statusCode(), visionAnswer.body());
        JsonNode visionResult = MAPPER.readTree(visionAnswer.body());
        assertEquals("vision-ok", visionResult.path("response").path("choices").get(0).path("content").asText());
        String visionCallId = visionResult.path("callId").asText();
        JsonNode visionRecord = MAPPER.readTree(send("GET", "/api/v1/model-calls/" + visionCallId, null).body()).path("call");
        String stored = visionRecord.path("request").toString();
        assertTrue(stored.contains("data-url omitted"));
        assertFalse(stored.contains("base64,AAAA"));

        Map<String, Object> toolChat = new LinkedHashMap<>(chat);
        toolChat.put("messages", List.of(Map.of("role", "user", "content", "call-tool")));
        toolChat.put("tools", List.of(Map.of("type", "function", "function", Map.of("name", "get_weather", "parameters", Map.of("type", "object")))));
        toolChat.put("tool_choice", "auto");
        HttpResponse<String> toolAnswer = send("POST", "/api/v1/models/chat?provider=stub-src", toolChat);
        assertEquals(200, toolAnswer.statusCode(), toolAnswer.body());
        JsonNode tool = MAPPER.readTree(toolAnswer.body()).path("response").path("choices").get(0);
        assertEquals("get_weather", tool.path("toolCalls").get(0).path("name").asText());
        assertEquals("{\"city\":\"Shanghai\"}", tool.path("toolCalls").get(0).path("argumentsJson").asText());
    }

    @Test
    void modelMetadataPreferencesPersistAndResetToDetectedValues() throws Exception {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("id", "pref-src");
        config.put("displayName", "Preference Stub");
        config.put("type", "openai-compatible");
        config.put("baseUrl", "http://127.0.0.1:" + STUB.getAddress().getPort() + "/v1");
        config.put("apiKey", "sk-pref-plain");
        config.put("timeoutMs", 5000);
        assertEquals(200, send("POST", "/api/v1/models/providers", config).statusCode());
        assertEquals(200, send("POST", "/api/v1/models/providers/pref-src/discover?refresh=true", null).statusCode());
        assertTrue(Files.isRegularFile(WORK_ROOT.resolve(".aether/models/catalog.json")));
        JsonNode initialModel = MAPPER.readTree(send("GET", "/api/v1/models", null).body()).path("providers").get(0);
        for (JsonNode provider : MAPPER.readTree(send("GET", "/api/v1/models", null).body()).path("providers")) {
            if ("pref-src".equals(provider.path("id").asText())) initialModel = provider.path("models").get(0);
        }
        assertFalse(initialModel.path("selected").asBoolean(true), "newly discovered models must not join chat automatically");
        assertEquals(5, initialModel.path("costStars").asInt(), "default cost stars must be 5");
        assertEquals(5, initialModel.path("performanceStars").asInt(), "default performance stars must be 5");
        assertEquals("default", initialModel.path("costStarsSource").asText());
        assertEquals("default", initialModel.path("performanceStarsSource").asText());

        Map<String, Object> preference = new LinkedHashMap<>();
        preference.put("modelId", "stub-vision");
        preference.put("contextLength", 4096);
        preference.put("multimodal", false);
        preference.put("selected", true);
        preference.put("costStars", 3);
        preference.put("performanceStars", 8);
        HttpResponse<String> saved = send("PUT", "/api/v1/models/providers/pref-src/model-preferences", preference);
        assertEquals(200, saved.statusCode(), saved.body());
        JsonNode savedResult = MAPPER.readTree(saved.body());
        assertEquals(4096, savedResult.path("model").path("contextLength").asInt());
        assertEquals("manual", savedResult.path("model").path("contextLengthSource").asText());
        assertFalse(savedResult.path("model").path("multimodal").asBoolean(true));
        assertEquals("manual", savedResult.path("model").path("multimodalSource").asText());
        assertTrue(savedResult.path("model").path("selected").asBoolean());
        assertEquals(3, savedResult.path("model").path("costStars").asInt());
        assertEquals(8, savedResult.path("model").path("performanceStars").asInt());
        assertEquals("manual", savedResult.path("model").path("costStarsSource").asText());
        assertEquals("manual", savedResult.path("model").path("performanceStarsSource").asText());
        String preferenceText = Files.readString(WORK_ROOT.resolve(".aether/models/model-preferences.json"));
        assertTrue(preferenceText.contains("\"contextLength\" : 4096"));
        assertTrue(preferenceText.contains("\"multimodal\" : false"));
        assertTrue(preferenceText.contains("\"selected\" : true"));
        assertTrue(preferenceText.contains("\"costStars\" : 3"));
        assertTrue(preferenceText.contains("\"performanceStars\" : 8"));

        JsonNode overview = MAPPER.readTree(send("GET", "/api/v1/models", null).body());
        JsonNode provider = null;
        for (JsonNode item : overview.path("providers")) {
            if ("pref-src".equals(item.path("id").asText())) provider = item;
        }
        assertNotNull(provider);
        JsonNode model = provider.path("models").get(0);
        assertEquals(4096, model.path("contextLength").asInt());
        assertEquals(2048, model.path("autoContextLength").asInt());
        assertEquals("manual", model.path("contextLengthSource").asText());
        assertFalse(model.path("multimodal").asBoolean(true));
        assertTrue(model.path("autoInputModalities").toString().contains("image"));
        assertTrue(model.path("selected").asBoolean());
        assertEquals(3, model.path("costStars").asInt());
        assertEquals(8, model.path("performanceStars").asInt());
        assertEquals("manual", model.path("costStarsSource").asText());

        ModelCatalogService reloaded = new ModelCatalogService(new WorkRoot(WORK_ROOT.toString()), MAPPER,
                "http://192.168.88.1:18080/v1", "http://127.0.0.1:18080/v1", "basalt-local");
        reloaded.load();
        JsonNode reloadedSource = MAPPER.valueToTree(reloaded.sourceView(reloaded.source("pref-src")));
        JsonNode reloadedModel = reloadedSource.path("models").get(0);
        assertEquals("stub-vision", reloadedModel.path("id").asText());
        assertEquals(4096, reloadedModel.path("contextLength").asInt());
        assertEquals(2048, reloadedModel.path("autoContextLength").asInt());
        assertEquals("manual", reloadedModel.path("contextLengthSource").asText());
        assertFalse(reloadedModel.path("multimodal").asBoolean(true));
        assertEquals("manual", reloadedModel.path("multimodalSource").asText());
        assertTrue(reloadedModel.path("selected").asBoolean());
        assertEquals(3, reloadedModel.path("costStars").asInt());
        assertEquals(8, reloadedModel.path("performanceStars").asInt());
        assertEquals("manual", reloadedModel.path("costStarsSource").asText());
        assertEquals("manual", reloadedModel.path("performanceStarsSource").asText());

        Map<String, Object> selectionOnly = new LinkedHashMap<>();
        selectionOnly.put("modelId", "stub-vision");
        selectionOnly.put("selected", false);
        HttpResponse<String> selectionResponse = send("PUT", "/api/v1/models/providers/pref-src/model-preferences", selectionOnly);
        assertEquals(200, selectionResponse.statusCode(), selectionResponse.body());
        JsonNode selectionModel = MAPPER.readTree(selectionResponse.body()).path("model");
        assertFalse(selectionModel.path("selected").asBoolean(true));
        assertEquals(4096, selectionModel.path("contextLength").asInt(), "selection-only update must preserve contextLength");
        assertFalse(selectionModel.path("multimodal").asBoolean(true), "selection-only update must preserve multimodal");
        assertEquals(3, selectionModel.path("costStars").asInt(), "selection-only update must preserve costStars");
        assertEquals(8, selectionModel.path("performanceStars").asInt(), "selection-only update must preserve performanceStars");

        Map<String, Object> selectAgain = new LinkedHashMap<>();
        selectAgain.put("modelId", "stub-vision");
        selectAgain.put("selected", true);
        assertEquals(200, send("PUT", "/api/v1/models/providers/pref-src/model-preferences", selectAgain).statusCode());

        Map<String, Object> reset = new LinkedHashMap<>();
        reset.put("modelId", "stub-vision");
        reset.put("contextLength", null);
        reset.put("multimodal", null);
        HttpResponse<String> resetResponse = send("PUT", "/api/v1/models/providers/pref-src/model-preferences", reset);
        assertEquals(200, resetResponse.statusCode(), resetResponse.body());
        JsonNode resetModel = MAPPER.readTree(resetResponse.body()).path("model");
        assertEquals(2048, resetModel.path("contextLength").asInt());
        assertEquals("provider", resetModel.path("contextLengthSource").asText());
        assertTrue(resetModel.path("multimodal").asBoolean(false));
        assertEquals("provider", resetModel.path("multimodalSource").asText());
        assertTrue(resetModel.path("selected").asBoolean(), "resetting auto capabilities must preserve chat selection");
        assertEquals(3, resetModel.path("costStars").asInt(), "resetting auto capabilities must preserve manual costStars");
        assertEquals(8, resetModel.path("performanceStars").asInt());

        Map<String, Object> resetStars = new LinkedHashMap<>();
        resetStars.put("modelId", "stub-vision");
        resetStars.put("costStars", null);
        resetStars.put("performanceStars", null);
        HttpResponse<String> resetStarsResponse = send("PUT", "/api/v1/models/providers/pref-src/model-preferences", resetStars);
        assertEquals(200, resetStarsResponse.statusCode(), resetStarsResponse.body());
        JsonNode resetStarsModel = MAPPER.readTree(resetStarsResponse.body()).path("model");
        assertEquals(5, resetStarsModel.path("costStars").asInt());
        assertEquals(5, resetStarsModel.path("performanceStars").asInt());
        assertEquals("default", resetStarsModel.path("costStarsSource").asText());
        assertEquals("default", resetStarsModel.path("performanceStarsSource").asText());
        assertTrue(resetStarsModel.path("selected").asBoolean(), "reset must preserve chat selection");
    }

    @Test
    void existingPreviewCatalogMigratesDiscoveredModelsToSelected() throws Exception {
        Path legacyRoot = Files.createTempDirectory("aether-model-legacy-");
        Path models = legacyRoot.resolve(".aether/models");
        Files.createDirectories(models);
        Files.writeString(models.resolve("catalog.json"), """
                {
                  "version": 1,
                  "providers": [{
                    "id": "basalt-local",
                    "baseUrl": "http://127.0.0.1:18080/v1",
                    "discoveredAt": "2026-12-28T00:00:00Z",
                    "models": [{
                      "id": "legacy-model", "ownedBy": "legacy", "contextLength": 65536,
                      "inputModalities": ["text"], "reasoningEfforts": [],
                      "defaultReasoningEffort": null, "status": null, "metadata": {}
                    }]
                  }]
                }
                """);
        Files.writeString(models.resolve("model-preferences.json"), """
                {
                  "version": 1,
                  "providers": [{
                    "id": "basalt-local",
                    "models": [{"id": "legacy-model", "contextLength": 32768, "multimodal": null}]
                  }]
                }
                """);
        ModelCatalogService migrated = new ModelCatalogService(new WorkRoot(legacyRoot.toString()), MAPPER,
                "http://192.168.88.1:18080/v1", "http://127.0.0.1:18080/v1", "basalt-local");
        migrated.load();
        JsonNode view = MAPPER.valueToTree(migrated.sourceView(migrated.source("basalt-local")));
        JsonNode legacyModel = view.path("models").get(0);
        assertEquals("legacy-model", legacyModel.path("id").asText());
        assertEquals(32768, legacyModel.path("contextLength").asInt());
        assertEquals(65536, legacyModel.path("autoContextLength").asInt());
        assertEquals("manual", legacyModel.path("contextLengthSource").asText());
        assertTrue(legacyModel.path("selected").asBoolean(), "the preview discovered all models as chat options");
        assertEquals(5, legacyModel.path("costStars").asInt(), "legacy preferences without stars must default to 5");
        assertEquals(5, legacyModel.path("performanceStars").asInt());
        assertEquals("default", legacyModel.path("costStarsSource").asText());
        String migratedPreferences = Files.readString(models.resolve("model-preferences.json"));
        assertTrue(migratedPreferences.contains("\"version\" : 3"));
        assertTrue(migratedPreferences.contains("\"selected\" : true"));
    }

    @Test
    void builtInBasaltIsEditableButCannotBeDeleted() throws Exception {
        JsonNode before = MAPPER.readTree(send("GET", "/api/v1/models", null).body()).path("providers").get(0);
        assertEquals("basalt-local", before.path("id").asText());
        Map<String, Object> original = new LinkedHashMap<>();
        original.put("id", "basalt-local");
        original.put("displayName", before.path("displayName").asText());
        original.put("type", "openai-compatible");
        original.put("baseUrl", before.path("baseUrl").asText());
        original.put("apiKey", before.path("apiKey").asText());
        List<String> originalFallback = new java.util.ArrayList<>();
        for (JsonNode item : before.path("fallbackBaseUrls")) originalFallback.add(item.asText());
        original.put("fallbackBaseUrls", originalFallback);
        original.put("timeoutMs", before.path("timeoutMs").asLong());
        original.put("enabled", before.path("enabled").asBoolean(true));

        Map<String, Object> edited = new LinkedHashMap<>(original);
        edited.put("displayName", "Basalt Local Edited");
        edited.put("baseUrl", "http://192.168.88.99:19090/v1");
        edited.put("apiKey", "sk-edited-builtin");
        edited.put("fallbackBaseUrls", List.of("http://127.0.0.1:19090/v1"));
        edited.put("timeoutMs", 45000);
        try {
            HttpResponse<String> update = send("PUT", "/api/v1/models/providers/basalt-local", edited);
            assertEquals(200, update.statusCode(), update.body());
            JsonNode source = MAPPER.readTree(update.body()).path("source");
            assertTrue(source.path("builtIn").asBoolean());
            assertEquals("Basalt Local Edited", source.path("displayName").asText());
            assertEquals("http://192.168.88.99:19090/v1", source.path("baseUrl").asText());
            assertEquals("sk-edited-builtin", source.path("apiKey").asText());
            assertEquals("http://127.0.0.1:19090/v1", source.path("fallbackBaseUrls").get(0).asText());
            assertEquals(45000, source.path("timeoutMs").asLong());
            String providers = Files.readString(WORK_ROOT.resolve(".aether/models/providers.json"));
            assertTrue(providers.contains("\"builtIn\" : true"));
            assertTrue(providers.contains("sk-edited-builtin"));

            HttpResponse<String> remove = send("DELETE", "/api/v1/models/providers/basalt-local", null);
            assertEquals(409, remove.statusCode(), remove.body());
            assertEquals("BUILTIN_MODEL_PROVIDER", MAPPER.readTree(remove.body()).path("error").path("code").asText());
            assertTrue(Files.readString(WORK_ROOT.resolve(".aether/models/providers.json")).contains("Basalt Local Edited"));
        } finally {
            HttpResponse<String> restored = send("PUT", "/api/v1/models/providers/basalt-local", original);
            assertEquals(200, restored.statusCode(), restored.body());
        }
        HttpResponse<String> afterRestore = send("GET", "/api/v1/models", null);
        JsonNode restoredSource = MAPPER.readTree(afterRestore.body()).path("providers").get(0);
        assertEquals(before.path("baseUrl").asText(), restoredSource.path("baseUrl").asText());
        assertEquals(before.path("apiKey").asText(), restoredSource.path("apiKey").asText());
    }

    @Test
    void streamingSseReturnsNormalizedEventsAndPersistsUsage() throws Exception {
        Map<String, Object> config = Map.of("id", "stream-src", "displayName", "Stream Stub", "type", "openai-compatible", "baseUrl", "http://127.0.0.1:" + STUB.getAddress().getPort() + "/v1", "apiKey", "sk-stream", "timeoutMs", 5000);
        assertEquals(200, send("POST", "/api/v1/models/providers", config).statusCode());
        Map<String, Object> chat = new LinkedHashMap<>();
        chat.put("model", "stub-vision");
        chat.put("messages", List.of(Map.of("role", "user", "content", "hello")));
        chat.put("stream", true);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/models/chat?provider=stream-src"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(chat))).build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        String body = response.body();
        assertTrue(body.contains("event:start"), body);
        assertTrue(body.contains("event:text_delta"), body);
        assertTrue(body.contains("\"delta\":\"stub \""), body);
        assertTrue(body.contains("\"delta\":\"stream\""), body);
        assertTrue(body.contains("event:response"), body);
        assertTrue(body.contains("\"totalTokens\":10"), body);
        assertTrue(body.contains("event:done"), body);
        JsonNode recent = MAPPER.readTree(send("GET", "/api/v1/model-calls?limit=5", null).body());
        boolean found = false;
        for (JsonNode call : recent.path("calls")) {
            if ("stream-src".equals(call.path("providerId").asText()) && call.path("stream").asBoolean()) {
                found = true;
                assertEquals("succeeded", call.path("status").asText());
                assertEquals(10, call.path("usage").path("totalTokens").asInt());
            }
        }
        assertTrue(found);
    }

    @Test
    void upstreamErrorIsNormalizedAndPluginModelProviderRegistryEnforcesNamespaces() throws Exception {
        Map<String, Object> config = Map.of("id", "err-src", "type", "openai-compatible", "baseUrl", "http://127.0.0.1:" + STUB.getAddress().getPort() + "/v1", "apiKey", "sk-err", "timeoutMs", 5000);
        assertEquals(200, send("POST", "/api/v1/models/providers", config).statusCode());
        Map<String, Object> chat = Map.of("model", "error-model", "messages", List.of(Map.of("role", "user", "content", "fail")));
        HttpResponse<String> response = send("POST", "/api/v1/models/chat?provider=err-src", chat);
        assertEquals(502, response.statusCode(), response.body());
        JsonNode error = MAPPER.readTree(response.body()).path("error");
        assertEquals("MODEL_AUTH_FAILED", error.path("code").asText());
        assertEquals(401, error.path("details").path("upstreamStatus").asInt());
        assertEquals("invalid_api_key", error.path("details").path("upstreamCode").asText());
        JsonNode recent = MAPPER.readTree(send("GET", "/api/v1/model-calls?limit=5", null).body());
        boolean failedRecordFound = false;
        for (JsonNode call : recent.path("calls")) {
            if ("err-src".equals(call.path("providerId").asText())) {
                failedRecordFound = true;
                assertEquals("failed", call.path("status").asText());
                assertEquals("MODEL_AUTH_FAILED", call.path("error").path("code").asText());
            }
        }
        assertTrue(failedRecordFound);
        JsonNode failedLedger = MAPPER.readTree(send("GET",
                "/api/v1/observability/tokens?granularity=total&providerId=err-src&model=error-model", null).body());
        JsonNode failedSummary = failedLedger.path("summary");
        assertEquals(1, failedSummary.path("requests").asInt());
        assertEquals(1, failedSummary.path("failed").asInt());
        assertEquals(1, failedSummary.path("usageUnknownRequests").asInt());
        assertTrue(failedSummary.path("totalTokens").isNull(), "failed call without usage must not be recorded as zero tokens");
        assertTrue(failedSummary.path("estimatedCost").isNull(), "usage-missing call must not have a fabricated zero cost");
        assertEquals(1, failedSummary.path("unpricedRequests").asInt());
        assertEquals("error-model", failedLedger.path("models").get(0).path("label").asText());

        ModelProvider plugin = new ModelProvider() {
            @Override public ModelProviderDescriptor descriptor() { return new ModelProviderDescriptor("vendor.stub", "Vendor Stub", "vendor-specific", "test slot"); }
            @Override public ModelResponse invoke(ModelRequest request, ModelStreamListener listener, com.zhiyong.HuJing.AetherEvolve.plugin.api.CancellationToken cancellation) { return null; }
        };
        registry.activateGeneration("test.plugin", "gen-1", List.of(plugin));
        assertNotNull(registry.find("vendor.stub"));
        assertTrue(registry.describe().stream().anyMatch(item -> "vendor.stub".equals(item.get("name")) && "test.plugin".equals(item.get("owner"))));
        assertThrows(IllegalArgumentException.class, () -> registry.activateGeneration("other.plugin", "gen-2", List.of(plugin)));
        registry.removeOwner("test.plugin");
        assertNull(registry.find("vendor.stub"));
    }

    @Test
    void tokenLedgerRecordsAttributionPriceSnapshotAndDynamicAnalytics() throws Exception {
        Map<String, Object> config = Map.of("id", "ledger-src", "displayName", "Ledger Stub", "type", "openai-compatible",
                "baseUrl", "http://127.0.0.1:" + STUB.getAddress().getPort() + "/v1", "apiKey", "sk-ledger", "timeoutMs", 5000);
        assertEquals(200, send("POST", "/api/v1/models/providers", config).statusCode());
        Map<String, Object> price = new LinkedHashMap<>();
        price.put("currency", "USD");
        price.put("rules", List.of(
                Map.of("providerId", "basalt-local", "modelPattern", "*", "promptPerMillion", 0.0, "completionPerMillion", 0.0),
                Map.of("providerId", "ledger-src", "modelPattern", "stub-*", "promptPerMillion", 2.0, "completionPerMillion", 6.0,
                        "note", "junit ledger rate")));
        HttpResponse<String> pricingUpdate = sendWithHeaders("PUT", "/api/v1/pricing", price, Map.of());
        assertEquals(200, pricingUpdate.statusCode(), pricingUpdate.body());
        assertEquals("USD", MAPPER.readTree(pricingUpdate.body()).path("currency").asText());

        String taskId = "task-" + UUID.randomUUID();
        String sessionId = "session-" + UUID.randomUUID();
        Map<String, Object> chat = new LinkedHashMap<>();
        chat.put("model", "stub-vision");
        chat.put("messages", List.of(Map.of("role", "user", "content", "ledger check")));
        HttpResponse<String> answer = sendWithHeaders("POST", "/api/v1/models/chat?provider=ledger-src", chat, Map.of(
                "X-Aether-Task-Id", taskId,
                "X-Aether-Session-Id", sessionId,
                "X-Aether-Feature", "junit-feature",
                "X-Aether-Caller", "junit-caller"));
        assertEquals(200, answer.statusCode(), answer.body());
        JsonNode result = MAPPER.readTree(answer.body());
        String callId = result.path("callId").asText();

        JsonNode call = MAPPER.readTree(send("GET", "/api/v1/model-calls/" + callId, null).body()).path("call");
        assertEquals(taskId, call.path("attribution").path("taskId").asText());
        assertEquals(sessionId, call.path("attribution").path("sessionId").asText());
        assertEquals("junit-feature", call.path("attribution").path("feature").asText());
        assertEquals("junit-caller", call.path("attribution").path("caller").asText());
        assertEquals("priced", call.path("pricing").path("status").asText());
        assertEquals("builtin:price-table", call.path("pricing").path("policy").asText());
        assertEquals("USD", call.path("pricing").path("currency").asText());
        assertEquals(0.000032, call.path("pricing").path("totalCost").asDouble(), 1e-12);
        assertTrue(call.path("tokenLedgerRecorded").asBoolean());

        String query = "/api/v1/observability/tokens?granularity=total&taskId=" + URLEncoder.encode(taskId, StandardCharsets.UTF_8)
                + "&sessionId=" + URLEncoder.encode(sessionId, StandardCharsets.UTF_8)
                + "&feature=junit-feature&caller=junit-caller&model=stub-vision";
        JsonNode tokens = MAPPER.readTree(send("GET", query, null).body());
        assertTrue(tokens.path("available").asBoolean());
        assertEquals("total", tokens.path("granularity").asText());
        assertEquals("USD", tokens.path("currency").asText());
        JsonNode summary = tokens.path("summary");
        assertEquals(1, summary.path("requests").asInt());
        assertEquals(1, summary.path("succeeded").asInt());
        assertEquals(0, summary.path("failed").asInt());
        assertEquals(10, summary.path("promptTokens").asInt());
        assertEquals(2, summary.path("completionTokens").asInt());
        assertEquals(12, summary.path("totalTokens").asInt());
        assertEquals(1, summary.path("pricedRequests").asInt());
        assertEquals(0, summary.path("unpricedRequests").asInt());
        assertEquals(0.000032, summary.path("estimatedCost").asDouble(), 1e-12);
        assertEquals("stub-vision", tokens.path("models").get(0).path("label").asText());
        assertEquals("ledger-src", tokens.path("models").get(0).path("providerId").asText());
        assertEquals(12, tokens.path("models").get(0).path("totalTokens").get(0).asInt());
        assertEquals("stub-vision", tokens.path("byModel").get(0).path("label").asText());
        assertEquals(taskId, tokens.path("byTask").get(0).path("taskId").asText());
        assertEquals(sessionId, tokens.path("bySession").get(0).path("sessionId").asText());
        assertEquals("junit-feature", tokens.path("byFeature").get(0).path("feature").asText());
        assertEquals("junit-caller", tokens.path("byCaller").get(0).path("caller").asText());
        assertEquals("builtin:price-table", tokens.path("pricing").path("tablePolicy").path("name").asText());

        HttpResponse<String> badGrain = send("GET", "/api/v1/observability/tokens?granularity=century", null);
        assertEquals(400, badGrain.statusCode(), badGrain.body());
        assertEquals("TOKEN_GRANULARITY_INVALID", MAPPER.readTree(badGrain.body()).path("error").path("code").asText());

        Map<String, Object> changed = new LinkedHashMap<>();
        changed.put("currency", "USD");
        changed.put("rules", List.of(
                Map.of("providerId", "basalt-local", "modelPattern", "*", "promptPerMillion", 0.0, "completionPerMillion", 0.0),
                Map.of("providerId", "ledger-src", "modelPattern", "stub-*", "promptPerMillion", 20.0, "completionPerMillion", 60.0,
                        "note", "changed after the call")));
        HttpResponse<String> changedPricing = sendWithHeaders("PUT", "/api/v1/pricing", changed, Map.of());
        assertEquals(200, changedPricing.statusCode(), changedPricing.body());
        JsonNode historical = MAPPER.readTree(send("GET", query, null).body());
        assertEquals(0.000032, historical.path("summary").path("estimatedCost").asDouble(), 1e-12);
        JsonNode historicalCall = MAPPER.readTree(send("GET", "/api/v1/model-calls/" + callId, null).body()).path("call");
        assertEquals(0.000032, historicalCall.path("pricing").path("totalCost").asDouble(), 1e-12);
        assertEquals("junit ledger rate", historicalCall.path("pricing").path("note").asText());
    }

    @Test
    void canceledStreamingModelCallIsRecordedAsCanceledWithUnknownUsage() throws Exception {
        ModelProvider slow = new ModelProvider() {
            @Override
            public ModelProviderDescriptor descriptor() {
                return new ModelProviderDescriptor("slow-cancel", "Slow Cancel", "openai-completions", "cancellation ledger fixture");
            }

            @Override
            public ModelResponse invoke(ModelRequest request, ModelStreamListener listener, CancellationToken cancellation) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (System.nanoTime() < deadline) {
                    cancellation.throwIfCancelled();
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        cancellation.throwIfCancelled();
                        throw new CancellationException("slow fixture interrupted");
                    }
                }
                throw new CancellationException("slow fixture deadline");
            }
        };
        registry.activateGeneration("test.cancel", "gen-cancel", List.of(slow));
        try {
            Map<String, Object> chat = new LinkedHashMap<>();
            chat.put("model", "slow-model");
            chat.put("messages", List.of(Map.of("role", "user", "content", "cancel me")));
            chat.put("stream", true);
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/models/chat?provider=slow-cancel"))
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .header("X-Aether-Feature", "cancel-fixture")
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(chat))).build();
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            assertEquals(200, response.statusCode());
            List<String> events = new java.util.ArrayList<>();
            String event = null;
            String callId = null;
            String errorCode = null;
            boolean cancelAccepted = false;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("event:")) {
                        event = line.substring(6).trim();
                    } else if (line.startsWith("data:") && event != null) {
                        JsonNode data = MAPPER.readTree(line.substring(5).trim());
                        events.add(event);
                        if ("start".equals(event)) {
                            callId = data.path("callId").asText();
                            HttpResponse<String> canceled = send("POST", "/api/v1/model-calls/" + callId + "/cancel", null);
                            assertEquals(200, canceled.statusCode(), canceled.body());
                            cancelAccepted = MAPPER.readTree(canceled.body()).path("canceled").asBoolean();
                        } else if ("error".equals(event)) {
                            errorCode = data.path("code").asText();
                        }
                    }
                }
            }
            assertNotNull(callId);
            assertTrue(cancelAccepted);
            assertTrue(events.contains("start"));
            assertTrue(events.contains("error"));
            assertEquals("MODEL_CANCELED", errorCode);

            JsonNode call = MAPPER.readTree(send("GET", "/api/v1/model-calls/" + callId, null).body()).path("call");
            assertEquals("canceled", call.path("status").asText());
            assertEquals("MODEL_CANCELED", call.path("error").path("code").asText());
            assertEquals("cancel-fixture", call.path("attribution").path("feature").asText());
            assertTrue(call.path("tokenLedgerRecorded").asBoolean());
            assertEquals("usage_missing", call.path("pricing").path("status").asText());

            JsonNode ledger = MAPPER.readTree(send("GET",
                    "/api/v1/observability/tokens?granularity=total&providerId=slow-cancel&model=slow-model", null).body());
            JsonNode summary = ledger.path("summary");
            assertEquals(1, summary.path("requests").asInt());
            assertEquals(1, summary.path("canceled").asInt());
            assertEquals(0, summary.path("succeeded").asInt());
            assertEquals(0, summary.path("failed").asInt());
            assertEquals(1, summary.path("usageUnknownRequests").asInt());
            assertTrue(summary.path("totalTokens").isNull());
            assertTrue(summary.path("estimatedCost").isNull());
            assertEquals(1, summary.path("unpricedRequests").asInt());
            assertEquals("slow-model", ledger.path("models").get(0).path("label").asText());
        } finally {
            registry.removeOwner("test.cancel");
        }
    }
}
