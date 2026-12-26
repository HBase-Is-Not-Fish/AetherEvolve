package com.zhiyong.HuJing.AetherEvolve.dag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DagTaskIntegrationTest {
    private static final Path WORK_ROOT = createWorkRoot();
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @Value("${local.server.port}")
    private int port;
    @Autowired
    private DagStateStore stateStore;
    @Autowired
    private DagTaskService dagTaskService;
    private String token;

    private static Path createWorkRoot() {
        try {
            return Files.createTempDirectory("aether-dag-integration-").toAbsolutePath().normalize();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @DynamicPropertySource
    static void register(DynamicPropertyRegistry registry) {
        registry.add("aether.work-root", () -> WORK_ROOT.toString());
    }

    @BeforeEach
    void login() throws Exception {
        HttpResponse<String> response = sendRaw("POST", "/api/v1/auth/login", "{\"username\":\"AetherEvolve\",\"password\":\"123456\"}");
        assertEquals(200, response.statusCode());
        token = json(response.body()).path("accessToken").asText();
    }

    private HttpResponse<String> send(String method, String path, Object body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + token);
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)));
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String stringBody(String body) {
        return body;
    }

    private HttpResponse<String> sendRaw(String method, String path, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + token);
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode json(String text) {
        return MAPPER.readTree(text);
    }

    private JsonNode getTask(String taskId) throws Exception {
        HttpResponse<String> response = send("GET", "/api/v1/tasks/" + taskId, null);
        assertEquals(200, response.statusCode(), response.body());
        return json(response.body());
    }

    private JsonNode awaitTask(String taskId, java.util.function.Predicate<JsonNode> predicate, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        JsonNode task = null;
        while (System.currentTimeMillis() < deadline) {
            task = getTask(taskId);
            if (predicate.test(task)) {
                return task;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("task condition not reached: " + task);
    }

    private static JsonNode node(JsonNode task, String id) {
        for (JsonNode node : task.path("nodes")) {
            if (id.equals(node.path("id").asText())) {
                return node;
            }
        }
        return null;
    }

    private static Map<String, Object> writeNode(String id, String path, String content, List<String> dependsOn) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("title", id);
        node.put("kind", "tool");
        node.put("toolName", "file-write");
        node.put("arguments", Map.of("path", path, "content", content));
        node.put("dependsOn", dependsOn);
        return node;
    }

    private static Map<String, Object> delayNode(String id, long durationMs, List<String> dependsOn) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("title", id);
        node.put("kind", "delay");
        node.put("durationMs", durationMs);
        node.put("dependsOn", dependsOn);
        return node;
    }

    @Test
    void diamondRunsBranchesInParallelAndJoins() throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("goal", "diamond parallelism");
        request.put("maxParallelism", 4);
        request.put("autoStart", true);
        request.put("nodes", List.of(
                delayNode("left", 400, List.of()),
                delayNode("right", 400, List.of()),
                writeNode("join", "dag/join.txt", "joined", List.of("left", "right"))));
        HttpResponse<String> created = send("POST", "/api/v1/tasks", request);
        assertEquals(200, created.statusCode(), created.body());
        String taskId = json(created.body()).path("taskId").asText();
        JsonNode done = awaitTask(taskId, task -> "succeeded".equals(task.path("status").asText()), 10000);
        assertEquals("succeeded", done.path("status").asText());
        assertEquals(1, done.path("revision").asInt());
        assertEquals("joined", Files.readString(WORK_ROOT.resolve("dag/join.txt")));
        Instant leftStart = null;
        Instant leftEnd = null;
        Instant rightStart = null;
        Instant rightEnd = null;
        for (JsonNode attempt : done.path("attempts")) {
            if ("left".equals(attempt.path("nodeId").asText())) {
                leftStart = Instant.parse(attempt.path("startedAt").asText());
                leftEnd = Instant.parse(attempt.path("endedAt").asText());
            } else if ("right".equals(attempt.path("nodeId").asText())) {
                rightStart = Instant.parse(attempt.path("startedAt").asText());
                rightEnd = Instant.parse(attempt.path("endedAt").asText());
            }
        }
        assertNotNull(leftStart);
        assertNotNull(rightStart);
        assertTrue(leftStart.isBefore(rightEnd) && rightStart.isBefore(leftEnd), "left/right attempts did not overlap");
        JsonNode events = json(send("GET", "/api/v1/tasks/" + taskId + "/events", null).body());
        List<String> types = new ArrayList<>();
        for (JsonNode event : events.path("events")) {
            types.add(event.path("type").asText());
        }
        assertTrue(types.contains("task.created"));
        assertTrue(types.contains("plan.revised") == false);
        assertTrue(types.stream().filter("node.succeeded"::equals).count() >= 3);
        assertTrue(types.contains("task.succeeded"));
    }

    @Test
    void reviseWhileRunningAddsReplacesAndRemovesOnlyUnexecutedNodes() throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("goal", "live revise");
        request.put("maxParallelism", 2);
        request.put("autoStart", true);
        request.put("nodes", List.of(
                delayNode("gate", 1200, List.of()),
                writeNode("remove-me", "dag/remove.txt", "bad", List.of("gate")),
                writeNode("replace-me", "dag/replace.txt", "old", List.of("gate")),
                writeNode("keep", "dag/keep.txt", "keep", List.of("gate"))));
        HttpResponse<String> created = send("POST", "/api/v1/tasks", request);
        assertEquals(200, created.statusCode(), created.body());
        String taskId = json(created.body()).path("taskId").asText();
        awaitTask(taskId, task -> "running".equals(task.path("status").asText())
                && "running".equals(node(task, "gate").path("status").asText()), 5000);

        Map<String, Object> revised = new LinkedHashMap<>();
        revised.put("reason", "operator changed pending work");
        revised.put("remove", List.of("remove-me"));
        revised.put("replace", List.of(writeNode("replace-me", "dag/replace.txt", "new", List.of("gate"))));
        revised.put("add", List.of(writeNode("added", "dag/added.txt", "added", List.of("gate"))));
        HttpResponse<String> response = send("POST", "/api/v1/tasks/" + taskId + "/plan/revise", revised);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode plan2 = json(response.body());
        assertEquals(2, plan2.path("revision").asInt());
        assertTrue(node(plan2, "remove-me") == null);
        assertNotNull(node(plan2, "added"));
        assertEquals("new", node(plan2, "replace-me").path("arguments").path("content").asText());
        assertEquals("pending", node(plan2, "added").path("status").asText());

        JsonNode done = awaitTask(taskId, task -> "succeeded".equals(task.path("status").asText()), 10000);
        assertEquals("succeeded", done.path("status").asText());
        assertFalse(Files.exists(WORK_ROOT.resolve("dag/remove.txt")));
        assertEquals("new", Files.readString(WORK_ROOT.resolve("dag/replace.txt")));
        assertEquals("added", Files.readString(WORK_ROOT.resolve("dag/added.txt")));
        assertEquals("keep", Files.readString(WORK_ROOT.resolve("dag/keep.txt")));
        for (JsonNode attempt : done.path("attempts")) {
            assertFalse("remove-me".equals(attempt.path("nodeId").asText()));
        }
    }

    @Test
    void invalidGraphsAndAttemptsToModifyExecutedNodesAreRejected() throws Exception {
        Map<String, Object> cycle = new LinkedHashMap<>();
        cycle.put("goal", "cycle");
        cycle.put("autoStart", false);
        cycle.put("nodes", List.of(writeNode("a", "dag/a.txt", "a", List.of("b")), writeNode("b", "dag/b.txt", "b", List.of("a"))));
        HttpResponse<String> cycleResponse = send("POST", "/api/v1/tasks", cycle);
        assertEquals(400, cycleResponse.statusCode());
        assertTrue(cycleResponse.body().contains("DAG_CYCLE"));

        Map<String, Object> missing = new LinkedHashMap<>();
        missing.put("goal", "missing dependency");
        missing.put("nodes", List.of(writeNode("a", "dag/a.txt", "a", List.of("nope"))));
        HttpResponse<String> missingResponse = send("POST", "/api/v1/tasks", missing);
        assertEquals(400, missingResponse.statusCode());
        assertTrue(missingResponse.body().contains("DAG_INVALID"));

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("goal", "executed protection");
        request.put("autoStart", true);
        request.put("maxParallelism", 2);
        request.put("nodes", List.of(
                writeNode("root", "dag/root.txt", "root", List.of()),
                delayNode("slow", 1000, List.of("root"))));
        HttpResponse<String> created = send("POST", "/api/v1/tasks", request);
        assertEquals(200, created.statusCode(), created.body());
        String taskId = json(created.body()).path("taskId").asText();
        awaitTask(taskId, task -> "running".equals(task.path("status").asText())
                && "succeeded".equals(node(task, "root").path("status").asText())
                && "running".equals(node(task, "slow").path("status").asText()), 5000);
        Map<String, Object> revise = new LinkedHashMap<>();
        revise.put("reason", "illegal");
        revise.put("remove", List.of("root"));
        HttpResponse<String> rejected = send("POST", "/api/v1/tasks/" + taskId + "/plan/revise", revise);
        assertEquals(409, rejected.statusCode(), rejected.body());
        assertTrue(rejected.body().contains("NODE_ALREADY_EXECUTED"));
        revise.clear();
        revise.put("replace", List.of(delayNode("slow", 10, List.of("root"))));
        HttpResponse<String> runningRejected = send("POST", "/api/v1/tasks/" + taskId + "/plan/revise", revise);
        assertEquals(409, runningRejected.statusCode(), runningRejected.body());
        JsonNode done = awaitTask(taskId, task -> "succeeded".equals(task.path("status").asText()), 8000);
        assertEquals("succeeded", done.path("status").asText());
        assertEquals(1, done.path("revision").asInt());
    }

    @Test
    void missingToolProducesFailedTaskWithoutCrashingHost() throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("goal", "missing tool");
        request.put("autoStart", true);
        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("id", "bad");
        bad.put("kind", "tool");
        bad.put("toolName", "tool.that.does.not.exist");
        bad.put("arguments", Map.of());
        request.put("nodes", List.of(bad));
        HttpResponse<String> created = send("POST", "/api/v1/tasks", request);
        assertEquals(200, created.statusCode(), created.body());
        String taskId = json(created.body()).path("taskId").asText();
        JsonNode done = awaitTask(taskId, task -> "failed".equals(task.path("status").asText()), 5000);
        assertEquals("failed", done.path("status").asText());
        assertTrue(done.path("error").path("code").asText().contains("NODE_FAILED"));
        assertEquals("failed", node(done, "bad").path("status").asText());
        assertEquals(200, sendRaw("GET", "/api/v1/health", null).statusCode());
    }

    @Test
    void interruptedSideEffectBecomesUnknownAndIsNotAutoRetried() throws Exception {
        String taskId = "task-recovery-unknown-" + java.util.UUID.randomUUID();
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("script", "echo would-run-again");
        arguments.put("workdir", ".");
        DagNodeSpec node = new DagNodeSpec("side", "side", "tool", List.of(), "command", arguments, 5000L, null);
        DagStateStore.TaskRow task = stateStore.createTask(taskId, "unsafe recovery", List.of(node), 2);
        stateStore.startAttempt(taskId, task.planId(), node, "att-recovery-unknown", 1);
        dagTaskService.recoverOnReady();
        JsonNode done = awaitTask(taskId, value -> "blocked".equals(value.path("status").asText()), 5000);
        assertEquals("unknown", node(done, "side").path("status").asText());
        assertEquals("blocked", done.path("status").asText());
        assertEquals(1, done.path("attempts").size());
        assertEquals("unknown", done.path("attempts").get(0).path("status").asText());
    }
}
