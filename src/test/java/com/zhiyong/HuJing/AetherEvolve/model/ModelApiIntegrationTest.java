package com.zhiyong.HuJing.AetherEvolve.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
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
}
