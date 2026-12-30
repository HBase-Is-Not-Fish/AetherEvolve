package com.zhiyong.HuJing.AetherEvolve.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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

import com.zhiyong.HuJing.AetherEvolve.model.ModelProviderRegistry;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelChoice;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProviderDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRequest;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelResponse;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelStreamListener;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelUsage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * O0 real-path coverage: DAG Attempt -> tool call, model call -> callId/session, unknown and unlinked semantics.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExecutionObservabilityIntegrationTest {
    private static final Path WORK_ROOT = createWorkRoot();
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @Value("${local.server.port}")
    private int port;
    @Autowired
    private ExecutionEventPublisher executionEvents;
    @Autowired
    private ModelProviderRegistry modelProviders;
    private String token;

    private static Path createWorkRoot() {
        try {
            return Files.createTempDirectory("aether-execution-integration-").toAbsolutePath().normalize();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("aether.work-root", () -> WORK_ROOT.toString());
    }

    @BeforeEach
    void login() throws Exception {
        HttpResponse<String> response = send("POST", "/api/v1/auth/login", Map.of("username", "AetherEvolve", "password", "123456"), Map.of());
        assertEquals(200, response.statusCode(), response.body());
        token = MAPPER.readTree(response.body()).path("accessToken").asText();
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
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void eventsCanBeReadNewestFirstAndInvalidOrderIsRejected() throws Exception {
        String type = "test.o0.order.desc";
        for (int i = 0; i < 3; i++) {
            ExecutionEventDraft draft = new ExecutionEventDraft(
                    "aevt:test-order:" + i + ":x", type, System.currentTimeMillis(), "test", "AetherEvolve",
                    null, "task-o0-order", null, null, null, null, null, null, null, null, "ok",
                    Map.of("index", i), null);
            ExecutionEventPublisher.Published published = executionEvents.publish(draft);
            assertTrue(published.inserted(), "fixture event " + i + " should be inserted");
        }

        JsonNode ascending = get("/api/v1/execution/events?type=" + type + "&limit=10");
        assertEquals("asc", ascending.path("order").asText());
        assertEquals(3, ascending.path("events").size(), ascending.toString());
        long firstSeq = ascending.path("events").get(0).path("localSeq").asLong();
        long lastSeq = ascending.path("events").get(2).path("localSeq").asLong();
        assertTrue(firstSeq < lastSeq, ascending.toString());

        JsonNode newest = get("/api/v1/execution/events?type=" + type + "&limit=2&order=desc");
        assertEquals("desc", newest.path("order").asText());
        assertEquals(2, newest.path("events").size(), newest.toString());
        assertEquals(lastSeq, newest.path("events").get(0).path("localSeq").asLong(), newest.toString());
        assertTrue(newest.path("events").get(0).path("localSeq").asLong()
                > newest.path("events").get(1).path("localSeq").asLong(), newest.toString());
        assertTrue(newest.path("hasMore").asBoolean(), newest.toString());
        long olderCursor = newest.path("events").get(1).path("localSeq").asLong();

        JsonNode older = get("/api/v1/execution/events?type=" + type + "&limit=2&order=desc&cursor=" + olderCursor);
        assertEquals(1, older.path("events").size(), older.toString());
        assertEquals(firstSeq, older.path("events").get(0).path("localSeq").asLong(), older.toString());
        assertFalse(older.path("hasMore").asBoolean(), older.toString());

        HttpResponse<String> invalid = send("GET", "/api/v1/execution/events?order=sideways", null, Map.of());
        assertEquals(400, invalid.statusCode(), invalid.body());
        assertEquals("EXECUTION_ORDER_INVALID",
                MAPPER.readTree(invalid.body()).path("error").path("code").asText(), invalid.body());
    }

    private JsonNode get(String path) throws Exception {
        HttpResponse<String> response = send("GET", path, null, Map.of());
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(response.body());
    }

    private JsonNode awaitTask(String taskId) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000L;
        JsonNode task = null;
        while (System.currentTimeMillis() < deadline) {
            task = get("/api/v1/tasks/" + taskId);
            if (task.path("status").asText().equals("succeeded") || task.path("status").asText().equals("failed")) {
                return task;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("DAG task did not reach a terminal state: " + task);
    }

    private static JsonNode event(JsonNode response, String type) {
        for (JsonNode event : response.path("events")) {
            if (type.equals(event.path("type").asText())) {
                return event;
            }
        }
        throw new AssertionError("event type not found: " + type + " in " + response);
    }

    private static void assertLinkage(JsonNode event, String field, boolean linked) {
        assertEquals(linked ? "linked" : "unlinked", event.path("linkage").path(field).asText(), field);
        assertTrue(linked != contains(event.path("unlinkedFields"), field), field + " unlinkedFields mismatch");
    }

    private static boolean contains(JsonNode array, String value) {
        for (JsonNode item : array) {
            if (value.equals(item.asText())) {
                return true;
            }
        }
        return false;
    }

    private static JsonNode lastEventId(JsonNode response, String type) {
        JsonNode result = null;
        for (JsonNode event : response.path("events")) {
            if (type.equals(event.path("type").asText())) {
                result = event;
            }
        }
        assertNotNull(result, type);
        return result;
    }

    @Test
    void realDagAttemptToolChainIsPersistedQueryablePaginatedAndRebuildable() throws Exception {
        String secretContent = "o0-chain-secret-do-not-copy";
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", "write-file");
        node.put("title", "write file");
        node.put("kind", "tool");
        node.put("toolName", "file-write");
        node.put("arguments", Map.of("path", "o0/chain.txt", "content", secretContent));
        node.put("dependsOn", List.of());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("goal", "O0 DAG chain fixture");
        body.put("autoStart", true);
        body.put("maxParallelism", 1);
        body.put("nodes", List.of(node));
        HttpResponse<String> created = send("POST", "/api/v1/tasks", body, Map.of());
        assertEquals(200, created.statusCode(), created.body());
        String taskId = MAPPER.readTree(created.body()).path("taskId").asText();
        JsonNode finished = awaitTask(taskId);
        assertEquals("succeeded", finished.path("status").asText(), finished.toString());

        JsonNode page = get("/api/v1/execution/events?taskId=" + taskId + "&limit=50");
        assertTrue(page.path("ok").asBoolean());
        assertEquals(1, page.path("contract").path("schemaVersion").asInt());
        assertEquals(4, page.path("events").size(), page.toString());
        JsonNode attemptStarted = event(page, "dag.attempt.started");
        JsonNode toolStarted = event(page, "tool.call.started");
        JsonNode toolCompleted = event(page, "tool.call.completed");
        JsonNode attemptCompleted = event(page, "dag.attempt.completed");
        String attemptId = attemptStarted.path("attemptId").asText();
        String planId = attemptStarted.path("planId").asText();
        String toolCallId = toolStarted.path("toolCallId").asText();
        assertEquals(attemptId, attemptCompleted.path("attemptId").asText());
        assertEquals(planId, attemptCompleted.path("planId").asText());
        assertEquals(toolCallId, toolCompleted.path("toolCallId").asText());
        assertEquals(1, attemptStarted.path("planRevision").asInt());
        assertEquals("write-file", attemptStarted.path("nodeId").asText());
        assertEquals("succeeded", attemptCompleted.path("status").asText());
        assertEquals("succeeded", toolCompleted.path("status").asText());
        assertEquals("write-file", toolStarted.path("nodeId").asText());
        assertEquals(attemptId, toolStarted.path("attemptId").asText());
        assertLinkage(attemptStarted, "taskId", true);
        assertLinkage(attemptStarted, "planId", true);
        assertLinkage(attemptStarted, "planRevision", true);
        assertLinkage(attemptStarted, "nodeId", true);
        assertLinkage(attemptStarted, "attemptId", true);
        assertLinkage(attemptStarted, "sessionId", false);
        assertLinkage(toolCompleted, "toolCallId", true);
        assertLinkage(toolCompleted, "callId", false);
        assertTrue(toolStarted.path("causationId").asText().equals(attemptStarted.path("eventId").asText()));
        assertEquals(toolStarted.path("eventId").asText(), toolCompleted.path("causationId").asText());
        assertEquals(toolCompleted.path("eventId").asText(), attemptCompleted.path("causationId").asText());
        assertFalse(page.toString().contains(secretContent), "tool arguments/output must not be copied into execution events");
        assertFalse(page.toString().contains("o0/chain.txt"), "tool arguments must not be copied into execution events");

        JsonNode pageOne = get("/api/v1/execution/events?taskId=" + taskId + "&limit=2");
        assertEquals(2, pageOne.path("events").size());
        assertTrue(pageOne.path("hasMore").asBoolean());
        String cursor = pageOne.path("nextCursor").asText();
        assertFalse(cursor.isBlank());
        JsonNode pageTwo = get("/api/v1/execution/events?taskId=" + taskId + "&limit=2&cursor=" + cursor);
        assertEquals(2, pageTwo.path("events").size());
        assertFalse(pageTwo.path("hasMore").asBoolean());
        List<String> ids = new ArrayList<>();
        pageOne.path("events").forEach(item -> ids.add(item.path("eventId").asText()));
        pageTwo.path("events").forEach(item -> ids.add(item.path("eventId").asText()));
        assertEquals(4, ids.stream().distinct().count());

        JsonNode timeline = get("/api/v1/execution/timeline?taskId=" + taskId);
        assertEquals(1, timeline.path("groupCount").asInt(), timeline.toString());
        JsonNode operation = timeline.path("operations").get(0);
        assertEquals("dag_attempt", operation.path("kind").asText());
        assertEquals("succeeded", operation.path("status").asText());
        assertFalse(operation.path("unknown").asBoolean());
        assertEquals(4, operation.path("eventIds").size());
        assertEquals(toolCallId, operation.path("toolCallIds").get(0).asText());
        assertEquals(planId, operation.path("planId").asText());
        assertLinkage(operation.path("events").get(0), "taskId", true);

        JsonNode health = get("/api/v1/execution/health");
        assertTrue(health.path("ok").asBoolean());
        assertTrue(health.path("eventStore").path("schemaVersions").toString().contains("3"));
        assertEquals(true, health.path("ingest").path("available").asBoolean());
        assertTrue(health.path("knownGaps").size() > 0);
    }

    @Test
    void realModelCallCoversCallIdAndSessionAndStillUsesExistingTokenLedger() throws Exception {
        ModelProvider provider = syntheticModelProvider();
        modelProviders.activateGeneration("test.o0.model", "gen-o0-model", List.of(provider));
        try {
            Map<String, String> attribution = Map.of(
                    "X-Aether-Task-Id", "o0-model-task",
                    "X-Aether-Session-Id", "o0-model-session",
                    "X-Aether-Feature", "o0-test",
                    "X-Aether-Caller", "o0-tester");
            Map<String, Object> chat = new LinkedHashMap<>();
            chat.put("model", "o0-model");
            chat.put("messages", List.of(Map.of("role", "user", "content", "o0 secret prompt must not enter execution events")));
            HttpResponse<String> answer = send("POST", "/api/v1/models/chat?provider=o0-test-provider", chat, attribution);
            assertEquals(200, answer.statusCode(), answer.body());
            JsonNode result = MAPPER.readTree(answer.body());
            String callId = result.path("callId").asText();
            assertFalse(callId.isBlank());

            JsonNode events = get("/api/v1/execution/events?callId=" + callId);
            assertEquals(2, events.path("events").size(), events.toString());
            JsonNode started = event(events, "model.call.started");
            JsonNode completed = event(events, "model.call.completed");
            assertEquals(callId, started.path("callId").asText());
            assertEquals("o0-model-task", started.path("taskId").asText());
            assertEquals("o0-model-session", started.path("sessionId").asText());
            assertEquals("o0-tester", started.path("actor").asText());
            assertEquals("o0-model-task", started.path("correlationId").asText());
            assertLinkage(started, "taskId", true);
            assertLinkage(started, "sessionId", true);
            assertLinkage(started, "planId", false);
            assertLinkage(started, "nodeId", false);
            assertEquals(started.path("eventId").asText(), completed.path("causationId").asText());
            assertEquals("succeeded", completed.path("status").asText());
            assertTrue(completed.path("payload").path("tokenLedgerRecorded").asBoolean());
            assertFalse(events.toString().contains("o0 secret prompt"), "model prompt body must not enter execution events");

            JsonNode tokens = get("/api/v1/observability/tokens?granularity=total&taskId=o0-model-task");
            assertEquals(1, tokens.path("summary").path("requests").asInt());
            assertEquals(15, tokens.path("summary").path("totalTokens").asInt());
            assertEquals(1, tokens.path("summary").path("unpricedRequests").asInt());

            Map<String, Object> unlinkedChat = new LinkedHashMap<>();
            unlinkedChat.put("model", "o0-model");
            unlinkedChat.put("messages", List.of(Map.of("role", "user", "content", "unlinked model call")));
            HttpResponse<String> unlinked = send("POST", "/api/v1/models/chat?provider=o0-test-provider", unlinkedChat, Map.of());
            assertEquals(200, unlinked.statusCode(), unlinked.body());
            String unlinkedCallId = MAPPER.readTree(unlinked.body()).path("callId").asText();
            JsonNode unlinkedEvents = get("/api/v1/execution/events?callId=" + unlinkedCallId);
            JsonNode unlinkedStarted = event(unlinkedEvents, "model.call.started");
            assertTrue(unlinkedStarted.path("sessionId").isNull());
            assertTrue(unlinkedStarted.path("taskId").isNull());
            assertLinkage(unlinkedStarted, "sessionId", false);
            assertLinkage(unlinkedStarted, "taskId", false);

            HttpResponse<String> tool = send("POST", "/api/v1/tools/system-info/invoke", Map.of("arguments", Map.of()), Map.of());
            assertEquals(200, tool.statusCode(), tool.body());
            String toolCallId = MAPPER.readTree(tool.body()).path("toolCallId").asText();
            JsonNode toolEvents = get("/api/v1/execution/events?toolCallId=" + toolCallId);
            JsonNode toolStarted = event(toolEvents, "tool.call.started");
            assertTrue(toolStarted.path("taskId").isNull());
            assertTrue(toolStarted.path("sessionId").isNull());
            assertLinkage(toolStarted, "taskId", false);
            assertLinkage(toolStarted, "sessionId", false);
        } finally {
            modelProviders.removeOwner("test.o0.model");
        }
    }

    @Test
    void startedWithoutTerminalIsUnknownAndReplayIsIdempotent() throws Exception {
        String eventId = ExecutionEventDraft.id("dag-attempt", "att-o0-unknown", "started");
        ExecutionEventDraft draft = new ExecutionEventDraft(
                eventId, "dag.attempt.started", System.currentTimeMillis(), "core.dag", "AetherEvolve",
                null, "task-o0-unknown", "plan-o0-unknown", 7, "node-o0-unknown", "att-o0-unknown",
                null, null, "task-o0-unknown", null, "running", Map.of("nodeKind", "tool"), null);
        ExecutionEventPublisher.Published first = executionEvents.publish(draft);
        ExecutionEventPublisher.Published replay = executionEvents.publish(draft);
        assertTrue(first.inserted());
        assertFalse(first.failed());
        assertFalse(replay.inserted());
        assertTrue(replay.duplicate());
        assertFalse(replay.failed());
        assertEquals(first.localSeq(), replay.localSeq());

        JsonNode events = get("/api/v1/execution/events?taskId=task-o0-unknown");
        assertEquals(1, events.path("events").size(), events.toString());
        assertTrue(events.path("events").get(0).path("sessionId").isNull());
        assertLinkage(events.path("events").get(0), "sessionId", false);
        JsonNode timeline = get("/api/v1/execution/timeline?taskId=task-o0-unknown");
        assertEquals(1, timeline.path("groupCount").asInt());
        JsonNode operation = timeline.path("operations").get(0);
        assertEquals("dag_attempt", operation.path("kind").asText());
        assertEquals("unknown", operation.path("status").asText());
        assertEquals("terminal_missing", operation.path("reason").asText());
        assertTrue(operation.path("unknown").asBoolean());
        assertFalse(operation.path("terminal").asBoolean());
        assertEquals(7, operation.path("planRevision").asInt());
        JsonNode replayCheck = get("/api/v1/execution/timeline?taskId=task-o0-unknown");
        assertEquals(1, replayCheck.path("groupCount").asInt());
    }

    private static ModelProvider syntheticModelProvider() {
        return new ModelProvider() {
            @Override
            public ModelProviderDescriptor descriptor() {
                return new ModelProviderDescriptor("o0-test-provider", "O0 Test Model", "openai-completions", "O0 integration fixture");
            }

            @Override
            public ModelResponse invoke(ModelRequest request, ModelStreamListener listener,
                                        com.zhiyong.HuJing.AetherEvolve.plugin.api.CancellationToken cancellation) {
                return new ModelResponse("o0-response", request.model(), "o0-test-provider",
                        List.of(new ModelChoice(0, "assistant", "o0-ok", null, "stop", List.of())),
                        new ModelUsage(10L, 5L, 15L, 0L, 0L));
            }
        };
    }
}
