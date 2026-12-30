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
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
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

    private static Map<String, Object> toolNode(String id, String toolName, Map<String, Object> arguments, List<String> dependsOn) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("title", id);
        node.put("kind", "tool");
        node.put("toolName", toolName);
        node.put("arguments", arguments);
        node.put("dependsOn", dependsOn);
        return node;
    }

    private static Map<String, Object> commandNode(String id, String script, List<String> dependsOn) {
        return toolNode(id, "command", Map.of("script", script, "workdir", "."), dependsOn);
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

    private List<String> eventTypes(String taskId) throws Exception {
        JsonNode events = json(send("GET", "/api/v1/tasks/" + taskId + "/events", null).body());
        List<String> types = new ArrayList<>();
        for (JsonNode event : events.path("events")) {
            types.add(event.path("type").asText());
        }
        return types;
    }

    private static int attemptsFor(JsonNode task, String nodeId) {
        int count = 0;
        for (JsonNode attempt : task.path("attempts")) {
            if (nodeId.equals(attempt.path("nodeId").asText())) {
                count++;
            }
        }
        return count;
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

        HttpResponse<String> denied = send("POST", "/api/v1/tasks/" + taskId + "/nodes/side/retry",
                Map.of("confirmUnsafe", false, "reason", "operator retry"));
        assertEquals(409, denied.statusCode(), denied.body());
        assertTrue(denied.body().contains("RETRY_UNSAFE_CONFIRMATION_REQUIRED"));
        assertEquals("blocked", getTask(taskId).path("status").asText());

        HttpResponse<String> confirmed = send("POST", "/api/v1/tasks/" + taskId + "/nodes/side/retry",
                Map.of("confirmUnsafe", true, "reason", "operator confirmed duplicate-effect risk"));
        assertEquals(200, confirmed.statusCode(), confirmed.body());
        JsonNode retried = awaitTask(taskId, value -> "succeeded".equals(value.path("status").asText())
                || "failed".equals(value.path("status").asText()), 15000);
        assertEquals("succeeded", retried.path("status").asText(), retried.toString());
        assertEquals("succeeded", node(retried, "side").path("status").asText());
        assertEquals(2, attemptsFor(retried, "side"));
        assertEquals("unknown", retried.path("attempts").get(0).path("status").asText());
        assertEquals("succeeded", retried.path("attempts").get(1).path("status").asText());
        assertTrue(eventTypes(taskId).contains("task.retry_requested"));
    }

    @Test
    void cancelRunningTaskInterruptsDelayAndNeverStartsDependents() throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("goal", "cancel running task");
        request.put("maxParallelism", 2);
        request.put("autoStart", true);
        request.put("nodes", List.of(
                delayNode("slow", 5000, List.of()),
                writeNode("after", "dag/cancel-after.txt", "must-not-run", List.of("slow"))));
        HttpResponse<String> created = send("POST", "/api/v1/tasks", request);
        assertEquals(200, created.statusCode(), created.body());
        String taskId = json(created.body()).path("taskId").asText();
        awaitTask(taskId, task -> "running".equals(task.path("status").asText())
                && "running".equals(node(task, "slow").path("status").asText()), 5000);

        HttpResponse<String> cancel = send("POST", "/api/v1/tasks/" + taskId + "/cancel", Map.of("reason", "operator canceled"));
        assertEquals(200, cancel.statusCode(), cancel.body());
        JsonNode canceled = awaitTask(taskId, task -> "canceled".equals(task.path("status").asText()), 8000);
        assertEquals("canceled", node(canceled, "slow").path("status").asText());
        assertEquals("canceled", node(canceled, "after").path("status").asText());
        assertEquals("TASK_CANCELED", canceled.path("error").path("code").asText());
        assertFalse(Files.exists(WORK_ROOT.resolve("dag/cancel-after.txt")));
        assertEquals(1, canceled.path("attempts").size());
        assertEquals("canceled", canceled.path("attempts").get(0).path("status").asText());

        // Canceling an already canceled task is idempotent; starting it is not.
        assertEquals(200, send("POST", "/api/v1/tasks/" + taskId + "/cancel", Map.of("reason", "again")).statusCode());
        assertEquals("canceled", getTask(taskId).path("status").asText());
        HttpResponse<String> start = send("POST", "/api/v1/tasks/" + taskId + "/start", null);
        assertEquals(409, start.statusCode(), start.body());
        assertTrue(start.body().contains("TASK_ALREADY_TERMINAL"));
        List<String> types = eventTypes(taskId);
        assertTrue(types.contains("task.cancel_requested"));
        assertTrue(types.contains("task.canceled"));
        assertTrue(types.contains("node.canceled"));
    }

    @Test
    void cancelCreatedTaskAndManualTaskRetryReopensIt() throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("goal", "cancel created then retry");
        request.put("autoStart", false);
        request.put("maxParallelism", 2);
        request.put("nodes", List.of(
                delayNode("first", 120, List.of()),
                delayNode("second", 120, List.of("first"))));
        HttpResponse<String> created = send("POST", "/api/v1/tasks", request);
        assertEquals(200, created.statusCode(), created.body());
        String taskId = json(created.body()).path("taskId").asText();
        assertEquals("created", getTask(taskId).path("status").asText());

        assertEquals(200, send("POST", "/api/v1/tasks/" + taskId + "/cancel", Map.of("reason", "created never started")).statusCode());
        JsonNode canceled = awaitTask(taskId, task -> "canceled".equals(task.path("status").asText()), 8000);
        assertEquals("canceled", node(canceled, "first").path("status").asText());
        assertEquals("canceled", node(canceled, "second").path("status").asText());
        assertEquals(0, canceled.path("attempts").size());

        HttpResponse<String> retry = send("POST", "/api/v1/tasks/" + taskId + "/retry",
                Map.of("confirmUnsafe", false, "reason", "run the canceled plan again"));
        assertEquals(200, retry.statusCode(), retry.body());
        JsonNode done = awaitTask(taskId, task -> "succeeded".equals(task.path("status").asText()), 10000);
        assertEquals("succeeded", done.path("status").asText());
        assertEquals("succeeded", node(done, "first").path("status").asText());
        assertEquals("succeeded", node(done, "second").path("status").asText());
        assertEquals(1, attemptsFor(done, "first"));
        assertEquals(1, attemptsFor(done, "second"));
        assertEquals(2, done.path("attempts").size());

        HttpResponse<String> retrySucceeded = send("POST", "/api/v1/tasks/" + taskId + "/retry",
                Map.of("reason", "should be rejected"));
        assertEquals(409, retrySucceeded.statusCode(), retrySucceeded.body());
        assertTrue(retrySucceeded.body().contains("TASK_NOT_RETRYABLE"));
    }

    @Test
    void automaticRetryUsesBackoffAndRespectsUnsafeDefaults() throws Exception {
        Map<String, Object> safe = toolNode("safe", "file-read", Map.of("path", "dag/missing-retry.txt"), List.of());
        safe.put("retryBackoffMs", 10);
        safe.put("retryBackoffMaxMs", 40);
        Map<String, Object> unsafe = commandNode("unsafe", "exit 1", List.of());
        unsafe.put("retryBackoffMs", 10);
        Map<String, Object> unsafeRetry = commandNode("unsafe-retry", "exit 1", List.of());
        unsafeRetry.put("retryUnsafe", true);
        unsafeRetry.put("maxAttempts", 2);
        unsafeRetry.put("retryBackoffMs", 10);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("goal", "retry policy defaults");
        request.put("autoStart", true);
        request.put("maxParallelism", 3);
        request.put("nodes", List.of(safe, unsafe, unsafeRetry));
        HttpResponse<String> created = send("POST", "/api/v1/tasks", request);
        assertEquals(200, created.statusCode(), created.body());
        String taskId = json(created.body()).path("taskId").asText();
        JsonNode done = awaitTask(taskId, task -> "failed".equals(task.path("status").asText()), 30000);
        assertEquals("failed", done.path("status").asText());
        assertEquals(3, attemptsFor(done, "safe"), "read tool must use the default 3 attempts");
        assertEquals(1, attemptsFor(done, "unsafe"), "side-effect tool must not auto-retry by default");
        assertEquals(2, attemptsFor(done, "unsafe-retry"), "explicit retryUnsafe must allow auto retry");
        assertEquals(3, done.path("retryCount").asLong());
        long scheduled = eventTypes(taskId).stream().filter("node.retry_scheduled"::equals).count();
        assertEquals(3, scheduled);
        assertNotNull(node(done, "safe").path("lastError"));
        assertTrue(node(done, "safe").path("maxAttempts").asInt() == 3);
        assertTrue(node(done, "safe").path("retryBackoffMs").asLong() == 10);
    }

    @Test
    void automaticRetryRecoversAfterTransientEnvironmentFailure() throws Exception {
        Path target = WORK_ROOT.resolve("dag/retry-heal.txt");
        Files.createDirectories(target);
        Files.writeString(target.resolve("blocker.txt"), "directory blocks the file target");
        Map<String, Object> heal = writeNode("heal", "dag/retry-heal.txt", "healed", List.of());
        heal.put("maxAttempts", 3);
        heal.put("retryBackoffMs", 1200);
        heal.put("retryBackoffMaxMs", 1200);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("goal", "transient failure heals");
        request.put("autoStart", true);
        request.put("nodes", List.of(heal));
        HttpResponse<String> created = send("POST", "/api/v1/tasks", request);
        assertEquals(200, created.statusCode(), created.body());
        String taskId = json(created.body()).path("taskId").asText();
        awaitTask(taskId, task -> "retry_wait".equals(node(task, "heal").path("status").asText())
                && attemptsFor(task, "heal") == 1, 10000);

        Files.delete(target.resolve("blocker.txt"));
        Files.delete(target);
        JsonNode done = awaitTask(taskId, task -> "succeeded".equals(task.path("status").asText()), 10000);
        assertEquals("succeeded", done.path("status").asText());
        assertEquals("healed", Files.readString(target));
        assertEquals(2, attemptsFor(done, "heal"));
        assertEquals("failed", done.path("attempts").get(0).path("status").asText());
        assertEquals("succeeded", done.path("attempts").get(1).path("status").asText());
        assertTrue(eventTypes(taskId).contains("node.retry_scheduled"));
    }

    @Test
    void checkpointIsReadDuringRecoveryAndRepairsMissingNodeState() throws Exception {
        String taskId = "task-checkpoint-" + java.util.UUID.randomUUID();
        DagNodeSpec node = new DagNodeSpec("read", "read", "tool", List.of(), "file-read",
                Map.of("path", "dag/missing-checkpoint.txt"), 5000L, null, 1, 10L, 10L, false);
        DagStateStore.TaskRow task = stateStore.createTask(taskId, "checkpoint recovery", List.of(node), 1);
        assertNotNull(stateStore.latestCheckpoint(taskId));

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + WORK_ROOT.resolve(".aether/state.sqlite"));
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM node_states WHERE task_id='" + taskId + "'");
        }
        dagTaskService.recoverOnReady();
        JsonNode done = awaitTask(taskId, value -> "failed".equals(value.path("status").asText()), 10000);
        assertEquals(1, done.path("attempts").size(), "node state repaired from checkpoint must execute");
        List<String> types = eventTypes(taskId);
        assertTrue(types.contains("node.recovered_from_checkpoint"));
        assertTrue(types.contains("task.checkpoint_verified"));

        HttpResponse<String> response = send("GET", "/api/v1/tasks/" + taskId + "/checkpoints?limit=5", null);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode checkpoints = json(response.body());
        assertTrue(checkpoints.path("checkpoints").size() >= 1);
        JsonNode latest = checkpoints.path("checkpoints").get(0);
        assertEquals(task.planId(), latest.path("state").path("planId").asText());
        assertTrue(latest.path("createdAt").asText().length() > 0);
    }

    @Test
    void complexFanOutFanInSkipEdgesAndIndependentComponentsExecute() throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("goal", "fan-out fan-in skip edge and independent subgraphs");
        request.put("maxParallelism", 4);
        request.put("autoStart", true);
        request.put("nodes", List.of(
                delayNode("root", 80, List.of()),
                delayNode("left", 120, List.of("root")),
                delayNode("right", 80, List.of("root")),
                delayNode("far", 60, List.of("root")),
                delayNode("join", 40, List.of("left", "right", "far")),
                delayNode("skip", 30, List.of("root", "join")),
                delayNode("other-root", 50, List.of()),
                delayNode("other-child", 50, List.of("other-root")),
                delayNode("solo", 20, List.of())));
        HttpResponse<String> created = send("POST", "/api/v1/tasks", request);
        assertEquals(200, created.statusCode(), created.body());
        String taskId = json(created.body()).path("taskId").asText();
        JsonNode done = awaitTask(taskId, task -> "succeeded".equals(task.path("status").asText()), 15000);
        assertEquals(9, done.path("attempts").size());
        for (JsonNode node : done.path("nodes")) {
            assertEquals("succeeded", node.path("status").asText(), node.path("id").asText());
        }

        Instant joinStart = null;
        Instant joinEnd = null;
        Instant skipStart = null;
        Instant skipEnd = null;
        Instant leftEnd = null;
        Instant rightEnd = null;
        Instant farEnd = null;
        for (JsonNode attempt : done.path("attempts")) {
            Instant start = Instant.parse(attempt.path("startedAt").asText());
            Instant end = Instant.parse(attempt.path("endedAt").asText());
            switch (attempt.path("nodeId").asText()) {
                case "join" -> {
                    joinStart = start;
                    joinEnd = end;
                }
                case "skip" -> {
                    skipStart = start;
                    skipEnd = end;
                }
                case "left" -> leftEnd = end;
                case "right" -> rightEnd = end;
                case "far" -> farEnd = end;
                default -> {
                }
            }
        }
        assertNotNull(joinStart);
        Instant fanInReady = leftEnd.isAfter(rightEnd) ? leftEnd : rightEnd;
        fanInReady = fanInReady.isAfter(farEnd) ? fanInReady : farEnd;
        assertFalse(joinStart.isBefore(fanInReady), "join must wait for all three fan-in dependencies");
        assertNotNull(skipStart);
        assertFalse(skipStart.isBefore(joinEnd), "skip edge must wait for its far dependency");
    }
}
