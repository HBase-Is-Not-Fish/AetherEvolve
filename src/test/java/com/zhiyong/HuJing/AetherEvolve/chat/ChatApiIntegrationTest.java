package com.zhiyong.HuJing.AetherEvolve.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChatApiIntegrationTest {
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private static final Path WORK_ROOT = createWorkRoot();
    private static final HttpServer STUB = startStub();
    private static final String TINY_PNG = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=";
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @Value("${local.server.port}")
    private int port;
    private String token;

    private static Path createWorkRoot() {
        try {
            return Files.createTempDirectory("aether-chat-integration-").toAbsolutePath().normalize();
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
            server.createContext("/v1/models", exchange -> respondJson(exchange, 200, """
                    {"object":"list","data":[{
                      "id":"chat-stub","object":"model","owned_by":"stub",
                      "context_length":32768,
                      "architecture":{"input_modalities":["text","image"]}
                    }]}
                    """));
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

    @BeforeEach
    void login() throws Exception {
        HttpResponse<String> response = send("POST", "/api/v1/auth/login", Map.of("username", "AetherEvolve", "password", "123456"));
        assertEquals(200, response.statusCode());
        token = MAPPER.readTree(response.body()).path("accessToken").asText();
    }

    private HttpResponse<String> send(String method, String path, Object body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String prepareSelectedProvider() throws Exception {
        String providerId = "chat-src-" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("id", providerId);
        config.put("displayName", "Chat History Stub");
        config.put("type", "openai-compatible");
        config.put("baseUrl", "http://127.0.0.1:" + STUB.getAddress().getPort() + "/v1");
        config.put("apiKey", "sk-chat-history");
        config.put("timeoutMs", 5000);
        assertEquals(200, send("POST", "/api/v1/models/providers", config).statusCode());
        HttpResponse<String> discovered = send("POST", "/api/v1/models/providers/" + providerId + "/discover?refresh=true", null);
        assertEquals(200, discovered.statusCode(), discovered.body());
        JsonNode model = MAPPER.readTree(discovered.body()).path("source").path("models").get(0);
        assertFalse(model.path("selected").asBoolean(true));
        Map<String, Object> select = new LinkedHashMap<>();
        select.put("modelId", "chat-stub");
        select.put("selected", true);
        HttpResponse<String> selected = send("PUT", "/api/v1/models/providers/" + providerId + "/model-preferences", select);
        assertEquals(200, selected.statusCode(), selected.body());
        return providerId;
    }

    private String createConversation() throws Exception {
        HttpResponse<String> response = send("POST", "/api/v1/chat/conversations", Map.of());
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(response.body()).path("conversation").path("id").asText();
    }

    private HttpResponse<String> appendTurn(String conversationId, String providerId, String content,
                                            List<Map<String, Object>> attachments) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("content", content);
        body.put("attachments", attachments);
        body.put("model", "chat-stub");
        body.put("providerId", providerId);
        return send("POST", "/api/v1/chat/conversations/" + conversationId + "/turns", body);
    }

    @Test
    void serverHistoryPersistsImagesAndIsScopedByUser() throws Exception {
        String providerId = prepareSelectedProvider();
        String conversationId = createConversation();

        HttpResponse<String> turnResponse = appendTurn(conversationId, providerId, "你好，**太衍**", List.of(Map.of(
                "name", "dot.png",
                "mimeType", "image/png",
                "dataUrl", TINY_PNG)));
        assertEquals(200, turnResponse.statusCode(), turnResponse.body());
        JsonNode turn = MAPPER.readTree(turnResponse.body());
        JsonNode userMessage = turn.path("userMessage");
        JsonNode assistantMessage = turn.path("assistantMessage");
        assertEquals("AetherEvolve", userMessage.path("userId").asText());
        assertEquals("user", userMessage.path("role").asText());
        assertEquals(1, userMessage.path("attachments").size());
        assertEquals("image/png", userMessage.path("attachments").get(0).path("mimeType").asText());
        assertEquals(TINY_PNG, userMessage.path("attachments").get(0).path("dataUrl").asText());
        assertEquals("assistant", assistantMessage.path("role").asText());
        assertEquals("streaming", assistantMessage.path("status").asText());
        assertEquals("chat-stub", assistantMessage.path("model").asText());
        assertEquals("你好，**太衍**", turn.path("conversation").path("title").asText());
        assertEquals(2, turn.path("conversation").path("messageCount").asInt());

        HttpResponse<String> detailResponse = send("GET", "/api/v1/chat/conversations/" + conversationId, null);
        assertEquals(200, detailResponse.statusCode(), detailResponse.body());
        JsonNode detail = MAPPER.readTree(detailResponse.body()).path("conversation");
        assertEquals("AetherEvolve", detail.path("userId").asText());
        assertEquals(2, detail.path("messages").size());
        assertEquals(1, detail.path("messages").get(0).path("attachments").size());

        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("content", "## 标题\n\n- 项目一\n- 项目二");
        patch.put("reasoning", "整理回答结构");
        patch.put("status", "done");
        patch.put("callId", "mc-chat-history");
        patch.put("model", "routed-model");
        patch.put("providerId", "routed-provider");
        patch.put("durationMs", 321);
        patch.put("usage", Map.of("promptTokens", 20, "completionTokens", 8, "totalTokens", 28));
        patch.put("error", null);
        patch.put("errorCode", null);
        HttpResponse<String> patched = send("PATCH",
                "/api/v1/chat/conversations/" + conversationId + "/messages/" + assistantMessage.path("id").asText(), patch);
        assertEquals(200, patched.statusCode(), patched.body());
        JsonNode savedMessage = MAPPER.readTree(patched.body()).path("message");
        assertEquals("done", savedMessage.path("status").asText());
        assertEquals("## 标题\n\n- 项目一\n- 项目二", savedMessage.path("content").asText());
        assertEquals("整理回答结构", savedMessage.path("reasoning").asText());
        assertEquals(28, savedMessage.path("usage").path("totalTokens").asInt());
        assertEquals(321, savedMessage.path("durationMs").asLong());
        assertEquals("routed-model", savedMessage.path("model").asText());
        assertEquals("routed-provider", savedMessage.path("providerId").asText());

        JsonNode list = MAPPER.readTree(send("GET", "/api/v1/chat/conversations", null).body()).path("conversations");
        JsonNode listed = null;
        for (JsonNode item : list) {
            if (conversationId.equals(item.path("id").asText())) listed = item;
        }
        assertNotNull(listed);
        assertEquals(2, listed.path("messageCount").asInt());
        assertTrue(listed.path("lastMessagePreview").asText().contains("标题"));

        ChatStore reloaded = new ChatStore(new WorkRoot(WORK_ROOT.toString()), MAPPER);
        reloaded.init();
        try {
            ChatConversationDetail persisted = reloaded.get("AetherEvolve", conversationId);
            assertEquals(2, persisted.messages().size());
            ChatMessage persistedAssistant = persisted.messages().get(1);
            assertEquals("done", persistedAssistant.status());
            assertEquals("## 标题\n\n- 项目一\n- 项目二", persistedAssistant.content());
            assertEquals("routed-model", persistedAssistant.model());
            assertEquals("routed-provider", persistedAssistant.providerId());
            assertEquals(1, persisted.messages().get(0).attachments().size());
            assertEquals(TINY_PNG, persisted.messages().get(0).attachments().get(0).dataUrl());

            String otherUser = "other-user-" + UUID.randomUUID();
            assertTrue(reloaded.list(otherUser).isEmpty());
            ApiException isolated = assertThrows(ApiException.class, () -> reloaded.get(otherUser, conversationId));
            assertEquals("CHAT_CONVERSATION_NOT_FOUND", isolated.code());
            ApiException isolatedUpdate = assertThrows(ApiException.class,
                    () -> reloaded.updateMessage(otherUser, conversationId, assistantMessage.path("id").asText(), Map.of("content", "hijack")));
            assertEquals("CHAT_MESSAGE_NOT_FOUND", isolatedUpdate.code());
        } finally {
            reloaded.shutdown();
        }
    }

    @Test
    void invalidImagesAndUnselectedModelsAreRejectedWithoutWritingMessages() throws Exception {
        String providerId = prepareSelectedProvider();
        String conversationId = createConversation();

        HttpResponse<String> invalidImage = appendTurn(conversationId, providerId, "看到图片吗", List.of(Map.of(
                "name", "bad.html",
                "mimeType", "image/png",
                "dataUrl", "data:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg==")));
        assertEquals(400, invalidImage.statusCode(), invalidImage.body());
        assertEquals("CHAT_ATTACHMENT_INVALID", MAPPER.readTree(invalidImage.body()).path("error").path("code").asText());

        HttpResponse<String> noMessages = send("GET", "/api/v1/chat/conversations/" + conversationId, null);
        assertEquals(0, MAPPER.readTree(noMessages.body()).path("conversation").path("messageCount").asInt());

        Map<String, Object> deselect = new LinkedHashMap<>();
        deselect.put("modelId", "chat-stub");
        deselect.put("selected", false);
        assertEquals(200, send("PUT", "/api/v1/models/providers/" + providerId + "/model-preferences", deselect).statusCode());
        HttpResponse<String> notSelected = appendTurn(conversationId, providerId, "不应写入", List.of());
        assertEquals(409, notSelected.statusCode(), notSelected.body());
        assertEquals("MODEL_NOT_SELECTED", MAPPER.readTree(notSelected.body()).path("error").path("code").asText());
        assertEquals(0, MAPPER.readTree(send("GET", "/api/v1/chat/conversations/" + conversationId, null).body())
                .path("conversation").path("messageCount").asInt());
    }

    @Test
    void assistantPatchIsScopedAndDeleteRemovesConversation() throws Exception {
        String providerId = prepareSelectedProvider();
        String conversationId = createConversation();
        HttpResponse<String> turnResponse = appendTurn(conversationId, providerId, "删除测试", List.of());
        assertEquals(200, turnResponse.statusCode(), turnResponse.body());
        JsonNode turn = MAPPER.readTree(turnResponse.body());
        String userMessageId = turn.path("userMessage").path("id").asText();
        String assistantMessageId = turn.path("assistantMessage").path("id").asText();

        HttpResponse<String> editUser = send("PATCH",
                "/api/v1/chat/conversations/" + conversationId + "/messages/" + userMessageId, Map.of("content", "tamper"));
        assertEquals(400, editUser.statusCode(), editUser.body());
        assertEquals("CHAT_MESSAGE_NOT_EDITABLE", MAPPER.readTree(editUser.body()).path("error").path("code").asText());

        HttpResponse<String> partial = send("PATCH",
                "/api/v1/chat/conversations/" + conversationId + "/messages/" + assistantMessageId, Map.of("content", "partial"));
        assertEquals(200, partial.statusCode(), partial.body());
        JsonNode partialMessage = MAPPER.readTree(partial.body()).path("message");
        assertEquals("partial", partialMessage.path("content").asText());
        assertEquals("streaming", partialMessage.path("status").asText());

        assertEquals(200, send("DELETE", "/api/v1/chat/conversations/" + conversationId, null).statusCode());
        HttpResponse<String> missing = send("GET", "/api/v1/chat/conversations/" + conversationId, null);
        assertEquals(404, missing.statusCode(), missing.body());
        assertEquals("CHAT_CONVERSATION_NOT_FOUND", MAPPER.readTree(missing.body()).path("error").path("code").asText());
        assertEquals(404, send("DELETE", "/api/v1/chat/conversations/" + conversationId, null).statusCode());
        JsonNode list = MAPPER.readTree(send("GET", "/api/v1/chat/conversations", null).body()).path("conversations");
        for (JsonNode item : list) {
            assertFalse(conversationId.equals(item.path("id").asText()), "deleted conversation must not appear in the list");
        }
    }

    @Test
    void interruptedStreamingMessagesAreRecoveredOnStartup() throws Exception {
        String providerId = prepareSelectedProvider();
        String conversationId = createConversation();
        HttpResponse<String> turnResponse = appendTurn(conversationId, providerId, "模拟中断", List.of());
        assertEquals(200, turnResponse.statusCode(), turnResponse.body());
        String assistantMessageId = MAPPER.readTree(turnResponse.body()).path("assistantMessage").path("id").asText();

        ChatStore restarted = new ChatStore(new WorkRoot(WORK_ROOT.toString()), MAPPER);
        restarted.init();
        try {
            ChatConversationDetail detail = restarted.get("AetherEvolve", conversationId);
            ChatMessage assistant = detail.messages().stream()
                    .filter(message -> message.id().equals(assistantMessageId)).findFirst().orElseThrow();
            assertEquals("error", assistant.status());
            assertEquals("CHAT_STREAM_INTERRUPTED", assistant.errorCode());
            assertTrue(assistant.error().contains("服务重启"));
        } finally {
            restarted.shutdown();
        }
    }
}
