package com.zhiyong.HuJing.AetherEvolve.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProviderDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRequest;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelResponse;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelStreamListener;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class OpenAiCompatibleProviderTest {
    private final ObjectMapper mapper = JsonMapper.builder().build();
    private HttpServer server;
    private OpenAiCompatibleProvider provider;
    private String base;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            byte[] out = """
                    {"object":"list","data":[{"id":"stub-vision","object":"model","owned_by":"stub","status":{"value":"loaded"},"architecture":{"input_modalities":["text","image"]},"context_length":2048,"reasoning":{"supported_efforts":["none","high"],"default_effort":"none"}}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.createContext("/v1/chat/completions", this::chat);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        provider = new OpenAiCompatibleProvider(mapper, "stub", "Stub OpenAI", base, "plain-test-key", 5000);
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private void chat(HttpExchange exchange) throws IOException {
        JsonNode body = mapper.readTree(exchange.getRequestBody().readAllBytes());
        String model = body.path("model").asText();
        String text = body.path("messages").toString();
        boolean stream = body.path("stream").asBoolean(false);
        if ("error-model".equals(model)) {
            byte[] out = "{\"error\":{\"message\":\"bad upstream key\",\"type\":\"authentication_error\",\"code\":\"invalid_api_key\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(401, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
            return;
        }
        boolean tool = text.contains("call-tool");
        boolean hasImage = text.contains("image_url");
        if (!stream) {
            String response;
            if (tool) {
                response = "{\"id\":\"chatcmpl-tool\",\"model\":\"stub-vision\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":null,\"tool_calls\":[{\"id\":\"call_stub\",\"type\":\"function\",\"function\":{\"name\":\"get_weather\",\"arguments\":\"{\\\"city\\\":\\\"Shanghai\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}],\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":3,\"total_tokens\":15,\"prompt_tokens_details\":{\"cached_tokens\":4},\"completion_tokens_details\":{\"reasoning_tokens\":0}}}";
            } else {
                response = "{\"id\":\"chatcmpl-text\",\"model\":\"stub-vision\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"" + (hasImage ? "vision-ok" : "stub-ok") + "\",\"reasoning_content\":\"short think\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":2,\"total_tokens\":12,\"prompt_tokens_details\":{\"cached_tokens\":3},\"completion_tokens_details\":{\"reasoning_tokens\":1}}}";
            }
            byte[] out = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
            return;
        }
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        try (var output = exchange.getResponseBody()) {
            write(output, ": keep-alive\n\n");
            if (tool) {
                write(output, "data: {\"id\":\"stream-tool\",\"model\":\"stub-vision\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,\"id\":\"call_stub\",\"type\":\"function\",\"function\":{\"name\":\"get_weather\",\"arguments\":\"{\\\"city\\\"\"}}]},\"finish_reason\":null}]}\n\n");
                write(output, "data: {\"id\":\"stream-tool\",\"model\":\"stub-vision\",\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\":\\\"Shanghai\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n");
            } else {
                write(output, "data: {\"id\":\"stream-text\",\"model\":\"stub-vision\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"reasoning_content\":\"think \"},\"finish_reason\":null}]}\n\n");
                write(output, "data: {\"id\":\"stream-text\",\"model\":\"stub-vision\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"stub \"},\"finish_reason\":null}]}\n\n");
                write(output, "data: {\"id\":\"stream-text\",\"model\":\"stub-vision\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"stream\"},\"finish_reason\":\"stop\"}]}\n\n");
            }
            write(output, "data: {\"id\":\"" + (tool ? "stream-tool" : "stream-text") + "\",\"model\":\"stub-vision\",\"choices\":[],\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":4,\"total_tokens\":24}}\n\n");
            write(output, "data: [DONE]\n\n");
        } catch (IOException ignored) {
        }
        exchange.close();
    }

    private static void write(java.io.OutputStream output, String text) throws IOException {
        output.write(text.getBytes(StandardCharsets.UTF_8));
        output.flush();
    }

    @Test
    void listsModelsWithBasaltStyleCapabilityMetadata() {
        List<ModelCapability> models = provider.listModels();
        assertEquals(1, models.size());
        ModelCapability model = models.getFirst();
        assertEquals("stub-vision", model.id());
        assertEquals(2048L, model.contextLength());
        assertEquals(List.of("text", "image"), model.inputModalities());
        assertEquals(List.of("none", "high"), model.reasoningEfforts());
        assertEquals("loaded", model.status());
    }

    @Test
    void nonStreamingSupportsTextReasoningVisionToolCallAndUsage() {
        ModelProviderDescriptor descriptor = provider.descriptor();
        assertEquals("openai-completions", descriptor.apiStyle());
        ModelRequest textRequest = new ModelRequest("stub-vision", List.of(Map.of("role", "user", "content", "hello")), null, null, false, Map.of("temperature", 0));
        ModelResponse text = provider.invoke(textRequest, ModelStreamListener.NOOP, null);
        assertEquals("stub-ok", text.choices().getFirst().content());
        assertEquals("short think", text.choices().getFirst().reasoningContent());
        assertEquals(12L, text.usage().totalTokens());
        assertEquals(3L, text.usage().cachedPromptTokens());
        assertEquals(1L, text.usage().reasoningTokens());

        ModelRequest vision = new ModelRequest("stub-vision", List.of(Map.of("role", "user", "content", List.of(Map.of("type", "text", "text", "what"), Map.of("type", "image_url", "image_url", Map.of("url", "data:image/png;base64,AAAA"))))), null, null, false, Map.of());
        assertEquals("vision-ok", provider.invoke(vision, ModelStreamListener.NOOP, null).choices().getFirst().content());

        ModelRequest toolRequest = new ModelRequest("stub-vision", List.of(Map.of("role", "user", "content", "call-tool")), List.of(Map.of("type", "function", "function", Map.of("name", "get_weather", "parameters", Map.of("type", "object")))), "auto", false, Map.of());
        ModelResponse tool = provider.invoke(toolRequest, ModelStreamListener.NOOP, null);
        assertEquals("tool_calls", tool.choices().getFirst().finishReason());
        assertEquals("get_weather", tool.choices().getFirst().toolCalls().getFirst().name());
        assertTrue(tool.choices().getFirst().toolCalls().getFirst().argumentsJson().contains("Shanghai"));
    }

    @Test
    void streamingAccumulatesDeltasToolCallsAndFinalUsage() {
        List<String> textDeltas = new ArrayList<>();
        List<String> reasoningDeltas = new ArrayList<>();
        ModelStreamListener listener = new ModelStreamListener() {
            @Override public void onTextDelta(String delta) { textDeltas.add(delta); }
            @Override public void onReasoningDelta(String delta) { reasoningDeltas.add(delta); }
        };
        ModelRequest textRequest = new ModelRequest("stub-vision", List.of(Map.of("role", "user", "content", "hello")), null, null, true, Map.of());
        ModelResponse text = provider.invoke(textRequest, listener, null);
        assertEquals(List.of("stub ", "stream"), textDeltas);
        assertEquals(List.of("think "), reasoningDeltas);
        assertEquals("stub stream", text.choices().getFirst().content());
        assertEquals("stream-text", text.id());
        assertEquals(24L, text.usage().totalTokens());

        List<String> argsDeltas = new ArrayList<>();
        ModelStreamListener toolListener = new ModelStreamListener() {
            @Override public void onToolCallDelta(int index, String id, String name, String argumentsDelta) {
                if (argumentsDelta != null) argsDeltas.add(argumentsDelta);
            }
        };
        ModelRequest toolRequest = new ModelRequest("stub-vision", List.of(Map.of("role", "user", "content", "call-tool")), List.of(Map.of("type", "function", "function", Map.of("name", "get_weather"))), "auto", true, Map.of());
        ModelResponse tool = provider.invoke(toolRequest, toolListener, null);
        assertEquals("{\"city\":\"Shanghai\"}", tool.choices().getFirst().toolCalls().getFirst().argumentsJson());
        assertEquals(List.of("{\"city\"", ":\"Shanghai\"}"), argsDeltas);
        assertEquals("call_stub", tool.choices().getFirst().toolCalls().getFirst().id());
    }

    @Test
    void normalizesUpstreamErrorsWithStableCodeAndDetails() {
        ModelRequest request = new ModelRequest("error-model", List.of(Map.of("role", "user", "content", "x")), null, null, false, Map.of());
        ApiException error = assertThrows(ApiException.class, () -> provider.invoke(request, ModelStreamListener.NOOP, null));
        assertEquals("MODEL_AUTH_FAILED", error.code());
        assertEquals(HttpStatus.BAD_GATEWAY, error.status());
        assertNotNull(error.details());
        assertEquals(401, error.details().get("upstreamStatus"));
        assertEquals("invalid_api_key", error.details().get("upstreamCode"));
        assertEquals("bad upstream key", error.getMessage());
    }
}
