package com.zhiyong.HuJing.AetherEvolve.react;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zhiyong.HuJing.AetherEvolve.execution.ExecutionEventPublisher;
import com.zhiyong.HuJing.AetherEvolve.model.ModelService;
import com.zhiyong.HuJing.AetherEvolve.plugin.ToolInvocationService;
import com.zhiyong.HuJing.AetherEvolve.plugin.ToolRegistry;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.CancellationToken;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolInvocation;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolKind;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 0.0.7.0 ReAct runner integration tests with a scripted OpenAI-compatible stub:
 * model-locked multi-step loop, tool failures/invalid arguments as observations, pause/resume without replay,
 * cancellation before pending side effects, hard budgets, timeout, and the mandatory read-only final review.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-30
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReActHostIntegrationTest {
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private static final Path WORK_ROOT = createWorkRoot();
    private static final HttpServer STUB = startStub();
    private static final String PROVIDER = "basalt-local";
    private static final String FLASH = "Qwen3.8-Flash-Next";
    private static final String SMALL = "Qwen4-35B-A3B";
    private static final String EFFECT_TOOL = "test.effect";
    private static final String EFFECT_ALIAS = "test_effect";
    private static final AtomicInteger ACT_CALLS = new AtomicInteger();
    private static final AtomicInteger REVIEW_CALLS = new AtomicInteger();
    private static final AtomicInteger EFFECT_INVOCATIONS = new AtomicInteger();
    private static final List<JsonNode> ACT_REQUESTS = new CopyOnWriteArrayList<>();
    private static final List<JsonNode> REVIEW_REQUESTS = new CopyOnWriteArrayList<>();
    private static volatile List<Script> actScripts = List.of();
    private static volatile List<Script> reviewScripts = List.of();
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    @Value("${local.server.port}")
    private int port;
    @Autowired
    private ToolRegistry toolRegistry;
    @Autowired
    private ModelService modelService;
    @Autowired
    private ToolInvocationService toolInvocations;
    @Autowired
    private ExecutionEventPublisher executionEventPublisher;
    @Autowired
    private ObjectMapper springMapper;
    @Autowired
    private ReActRunStore runStore;
    private String token;

    private static Path createWorkRoot() {
        try {
            return Files.createTempDirectory("aether-react-integration-").toAbsolutePath().normalize();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @DynamicPropertySource
    static void register(DynamicPropertyRegistry registry) {
        registry.add("aether.work-root", () -> WORK_ROOT.toString());
    }

    private static final class Script {
        private final int status;
        private final String body;
        private final boolean blocking;
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        private Script(int status, String body, boolean blocking) {
            this.status = status;
            this.body = body;
            this.blocking = blocking;
            if (!blocking) {
                release.countDown();
            }
        }

        private static Script immediate(String body) {
            return new Script(200, body, false);
        }

        private static Script blocking(String body) {
            return new Script(200, body, true);
        }

        private void release() {
            release.countDown();
        }
    }

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/models", exchange -> respond(exchange, 200, modelsJson()));
            server.createContext("/v1/chat/completions", ReActHostIntegrationTest::chat);
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String modelsJson() {
        return "{\"object\":\"list\",\"data\":["
                + "{\"id\":\"" + FLASH + "\",\"object\":\"model\",\"owned_by\":\"stub\",\"context_length\":1048576,\"architecture\":{\"input_modalities\":[\"text\",\"image\"]}},"
                + "{\"id\":\"" + SMALL + "\",\"object\":\"model\",\"owned_by\":\"stub\",\"context_length\":1048576,\"architecture\":{\"input_modalities\":[\"text\",\"image\"]}}"
                + "]}";
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        try {
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
        } finally {
            exchange.close();
        }
    }

    private static void chat(HttpExchange exchange) {
        try {
            JsonNode request = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
            String system = request.path("messages").path(0).path("content").asText("");
            boolean review = system.contains("final verification reviewer");
            List<Script> scripts = review ? reviewScripts : actScripts;
            int index = (review ? REVIEW_CALLS : ACT_CALLS).getAndIncrement();
            (review ? REVIEW_REQUESTS : ACT_REQUESTS).add(request);
            Script script = index < scripts.size() ? scripts.get(index)
                    : new Script(500, "{\"error\":{\"message\":\"stub script exhausted at " + index + "\"}}", false);
            script.entered.countDown();
            try {
                if (!script.release.await(30, TimeUnit.SECONDS)) {
                    respond(exchange, 504, "{\"error\":{\"message\":\"script release timed out\"}}");
                    return;
                }
                respond(exchange, script.status, script.body);
            } finally {
                // no-op; response already closed
            }
        } catch (Exception exception) {
            try {
                exchange.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String chatResponse(String content, List<Map<String, Object>> toolCalls, String finishReason) {
        try {
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("role", "assistant");
            message.put("content", content);
            if (toolCalls != null && !toolCalls.isEmpty()) {
                message.put("tool_calls", toolCalls);
            }
            Map<String, Object> choice = new LinkedHashMap<>();
            choice.put("index", 0);
            choice.put("message", message);
            choice.put("finish_reason", finishReason);
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("id", "chatcmpl-react-test");
            response.put("object", "chat.completion");
            response.put("model", FLASH);
            response.put("choices", List.of(choice));
            response.put("usage", Map.of("prompt_tokens", 11, "completion_tokens", 7, "total_tokens", 18));
            return MAPPER.writeValueAsString(response);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static Map<String, Object> toolCall(String id, String name, String argumentsJson) {
        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", name);
        function.put("arguments", argumentsJson);
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("id", id);
        call.put("type", "function");
        call.put("function", function);
        return call;
    }

    private static String toolResponse(String id, String name, String argumentsJson) {
        return chatResponse(null, List.of(toolCall(id, name, argumentsJson)), "tool_calls");
    }

    private static String multiToolResponse(List<Map<String, Object>> calls) {
        return chatResponse(null, calls, "tool_calls");
    }

    private static String finalResponse(String content) {
        return chatResponse(content, List.of(), "stop");
    }

    @BeforeEach
    void prepare() throws Exception {
        actScripts = List.of();
        reviewScripts = List.of();
        ACT_CALLS.set(0);
        REVIEW_CALLS.set(0);
        EFFECT_INVOCATIONS.set(0);
        ACT_REQUESTS.clear();
        REVIEW_REQUESTS.clear();
        if (toolRegistry.find(EFFECT_TOOL) == null) {
            toolRegistry.registerBuiltin(new EffectTool());
        }
        HttpResponse<String> login = send("POST", "/api/v1/auth/login", Map.of("username", "AetherEvolve", "password", "123456"));
        assertEquals(200, login.statusCode(), login.body());
        token = MAPPER.readTree(login.body()).path("accessToken").asText();
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("id", PROVIDER);
        source.put("displayName", "Basalt Local");
        source.put("type", "openai-compatible");
        source.put("baseUrl", "http://127.0.0.1:" + STUB.getAddress().getPort() + "/v1");
        source.put("apiKey", "basalt-local");
        source.put("fallbackBaseUrls", List.of());
        source.put("timeoutMs", 60000);
        source.put("enabled", true);
        HttpResponse<String> updated = send("PUT", "/api/v1/models/providers/" + PROVIDER, source);
        assertEquals(200, updated.statusCode(), updated.body());
        HttpResponse<String> discovered = send("POST", "/api/v1/models/providers/" + PROVIDER + "/discover?refresh=true", null);
        assertEquals(200, discovered.statusCode(), discovered.body());
    }

    @AfterEach
    void releaseScripts() {
        for (Script script : actScripts) {
            script.release();
        }
        for (Script script : reviewScripts) {
            script.release();
        }
    }

    @Test
    void modelLockedMultiStepLoopAndFinalReadonlyReview() throws Exception {
        actScripts = List.of(
                Script.immediate(toolResponse("call_sys_1", "system-info", "{}")),
                Script.immediate(finalResponse("当前节点 Java 版本与 OS 信息已由 system-info 读取。")));
        reviewScripts = List.of(
                Script.immediate(toolResponse("call_sys_2", "system-info", "{}")),
                Script.immediate(finalResponse("{\"verdict\":\"pass\",\"reason\":\"fresh read-only system-info re-check passed\"}")));
        Map<String, Object> body = runBody("请查询当前节点真实的 Java 版本与操作系统信息，并给出最终回答。", List.of("system-info"), limits(6, 4, 30000, 3, 2));

        JsonNode created = create(body);
        String runId = created.path("runId").asText();
        JsonNode run = await(runId, Set.of("completed", "failed", "limited", "timeout", "canceled"), 15000);

        assertEquals("completed", run.path("status").asText(), run.toString());
        assertEquals("review", run.path("phase").asText());
        assertEquals("FINAL_ANSWER", run.path("stopReason").asText());
        assertTrue(run.path("finalAnswer").asText().contains("Java"), run.toString());
        assertEquals("assistant", run.path("finalAnswerSource").asText());
        assertEquals(2, run.path("roundCount").asInt());
        assertEquals(1, run.path("toolCallCount").asInt());
        assertEquals(2, run.path("review").path("roundCount").asInt());
        assertEquals(1, run.path("review").path("toolCallCount").asInt());
        assertEquals("passed", run.path("review").path("status").asText());
        assertEquals("pass", run.path("review").path("verdict").asText());
        assertEquals(1, run.path("toolCalls").size());
        JsonNode toolEntry = run.path("toolCalls").get(0);
        assertEquals("system-info", toolEntry.path("toolName").asText());
        assertEquals("succeeded", toolEntry.path("status").asText());
        assertTrue(toolEntry.path("invoked").asBoolean());
        assertTrue(toolEntry.path("toolCallId").asText().startsWith("tc-"), toolEntry.toString());
        assertTrue(toolEntry.path("observation").asText().contains("javaVersion"), toolEntry.toString());

        for (JsonNode round : run.path("rounds")) {
            assertLockedRouting(round);
        }
        for (JsonNode round : run.path("review").path("rounds")) {
            assertLockedRouting(round);
        }
        assertEquals(2, ACT_CALLS.get());
        assertEquals(2, REVIEW_CALLS.get());
        assertTrue(ACT_REQUESTS.stream().allMatch(request -> request.path("model").asText().equals(FLASH)));
        assertTrue(REVIEW_REQUESTS.stream().allMatch(request -> request.path("model").asText().equals(FLASH)));
        assertTrue(ACT_REQUESTS.get(0).path("tools").toString().contains("system-info"));
        assertTrue(ACT_REQUESTS.get(1).path("messages").toString().contains("\"role\":\"tool\""));
        assertTrue(REVIEW_REQUESTS.get(0).path("tools").toString().contains("system-info"));
        assertFalse(REVIEW_REQUESTS.get(0).path("tools").toString().contains("test.effect"));
        assertTrue(REVIEW_REQUESTS.get(0).path("messages").path(1).path("content").asText().contains("Re-check"));
        assertTrue(REVIEW_REQUESTS.get(1).path("messages").toString().contains("role\":\"tool\""));

        String callId = run.path("rounds").get(0).path("callId").asText();
        HttpResponse<String> callResponse = send("GET", "/api/v1/model-calls/" + callId, null);
        assertEquals(200, callResponse.statusCode(), callResponse.body());
        JsonNode call = MAPPER.readTree(callResponse.body()).path("call");
        assertEquals("react", call.path("attribution").path("feature").asText(), call.toString());
        assertEquals(runId, call.path("attribution").path("taskId").asText(), call.toString());
        assertEquals("locked", call.path("routing").path("status").asText(), call.toString());
        JsonNode ledger = MAPPER.readTree(send("GET",
                "/api/v1/observability/tokens?granularity=total&feature=react&taskId=" + runId, null).body());
        assertEquals(4, ledger.path("summary").path("requests").asInt(), ledger.toString());
        assertEquals(72, ledger.path("summary").path("totalTokens").asInt(), ledger.toString());
    }

    @Test
    void runListIncludesAggregatedUsageAndStatusCounts() throws Exception {
        actScripts = List.of(
                Script.immediate(toolResponse("call_list_sys_1", "system-info", "{}")),
                Script.immediate(finalResponse("已读取当前节点信息，用于可观测性列表测试。")));
        reviewScripts = List.of(
                Script.immediate(toolResponse("call_list_sys_2", "system-info", "{}")),
                Script.immediate(finalResponse("{\"verdict\":\"pass\",\"reason\":\"fresh read-only re-check passed for list test\"}")));
        Map<String, Object> body = runBody("为执行观测列表生成一次真实只读工具调用。", List.of("system-info"), limits(6, 4, 30000, 3, 2));

        JsonNode created = create(body);
        String runId = created.path("runId").asText();
        JsonNode run = await(runId, Set.of("completed", "failed", "limited", "timeout", "canceled"), 15000);
        assertEquals("completed", run.path("status").asText(), run.toString());

        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/react/runs?limit=50"))
                .header("Authorization", "Bearer " + token).GET().build();
        HttpResponse<String> listed = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, listed.statusCode(), listed.body());
        JsonNode list = MAPPER.readTree(listed.body());
        assertTrue(list.path("ok").asBoolean(), list.toString());
        assertTrue(list.path("total").asInt() >= 1, list.toString());
        assertTrue(list.path("counts").path("completed").asInt() >= 1, list.toString());
        JsonNode summary = null;
        for (JsonNode item : list.path("runs")) {
            if (runId.equals(item.path("runId").asText())) {
                summary = item;
                break;
            }
        }
        assertNotNull(summary, list.toString());
        assertEquals("completed", summary.path("status").asText());
        assertEquals("pass", summary.path("reviewVerdict").asText());
        JsonNode usage = summary.path("usage");
        assertEquals(4, usage.path("calls").asInt(), usage.toString());
        assertEquals(4, usage.path("knownUsageCalls").asInt(), usage.toString());
        assertEquals(0, usage.path("unknownUsageCalls").asInt(), usage.toString());
        assertEquals(72, usage.path("totalTokens").asInt(), usage.toString());
        assertEquals(44, usage.path("promptTokens").asInt(), usage.toString());
        assertEquals(28, usage.path("completionTokens").asInt(), usage.toString());
        assertFalse(summary.has("messages"), "run list summaries must not carry the full persisted message list");

        long summed = 0;
        for (JsonNode round : run.path("rounds")) {
            summed += round.path("usage").path("totalTokens").asLong();
        }
        for (JsonNode round : run.path("review").path("rounds")) {
            summed += round.path("usage").path("totalTokens").asLong();
        }
        assertEquals(72L, summed);
    }

    @Test
    void toolFailuresInvalidArgumentsAndUnknownToolsBecomeObservations() throws Exception {
        List<Map<String, Object>> calls = new ArrayList<>();
        calls.add(toolCall("call_ok", "system-info", "{}"));
        calls.add(toolCall("call_unknown", "missing.unknown_tool", "{}"));
        calls.add(toolCall("call_bad_args", "file-read", "{not-json"));
        actScripts = List.of(
                Script.immediate(multiToolResponse(calls)),
                Script.immediate(finalResponse("工具结果：system-info 成功；另外两个调用被宿主拒绝。")));
        reviewScripts = List.of(
                Script.immediate(toolResponse("call_recheck", "system-info", "{}")),
                Script.immediate(finalResponse("{\"verdict\":\"pass\",\"reason\":\"re-read system-info after tool errors\"}")));
        Map<String, Object> body = runBody("查询系统信息；如果工具失败就如实说明。",
                List.of("system-info", "file-read"), limits(5, 6, 30000, 3, 2));

        JsonNode run = await(create(body).path("runId").asText(), Set.of("completed", "failed", "limited", "timeout", "canceled"), 15000);
        assertEquals("completed", run.path("status").asText(), run.toString());
        assertEquals(3, run.path("toolCallCount").asInt());
        assertEquals(3, run.path("toolCalls").size());
        JsonNode ok = run.path("toolCalls").get(0);
        JsonNode unknown = run.path("toolCalls").get(1);
        JsonNode badArgs = run.path("toolCalls").get(2);
        assertEquals("succeeded", ok.path("status").asText());
        assertEquals("rejected", unknown.path("status").asText());
        assertEquals("TOOL_NOT_FOUND", unknown.path("error").path("code").asText());
        assertFalse(unknown.path("invoked").asBoolean());
        assertEquals("rejected", badArgs.path("status").asText());
        assertEquals("TOOL_ARGUMENT_INVALID", badArgs.path("error").path("code").asText());
        assertTrue(run.path("messages").toString().contains("TOOL_ARGUMENT_INVALID"));
        assertTrue(run.path("messages").toString().contains("TOOL_NOT_FOUND"));
        assertEquals("FINAL_ANSWER", run.path("stopReason").asText());
        assertEquals("passed", run.path("review").path("status").asText());
    }

    @Test
    void actualToolFailureBecomesObservationAndLoopContinues() throws Exception {
        actScripts = List.of(
                Script.immediate(toolResponse("call_missing_file", "file-read", "{\"path\":\"no-such-react-file.txt\"}")),
                Script.immediate(finalResponse("file-read 失败：文件不存在；已如实报告，没有编造文件内容。")));
        reviewScripts = List.of(
                Script.immediate(toolResponse("call_review_sys", "system-info", "{}")),
                Script.immediate(finalResponse("{\"verdict\":\"pass\",\"reason\":\"checked the tool failure evidence\"}")));
        Map<String, Object> body = runBody("读取 no-such-react-file.txt；失败的话如实说明。",
                List.of("file-read", "system-info"), limits(5, 4, 30000, 3, 2));
        JsonNode run = await(create(body).path("runId").asText(), Set.of("completed", "failed", "limited", "timeout", "canceled"), 15000);
        assertEquals("completed", run.path("status").asText(), run.toString());
        JsonNode entry = run.path("toolCalls").get(0);
        assertEquals("failed", entry.path("status").asText());
        assertFalse(entry.path("ok").asBoolean());
        assertTrue(entry.path("invoked").asBoolean());
        assertEquals("FILE_NOT_FOUND", entry.path("error").path("code").asText());
        assertTrue(entry.path("observation").asText().contains("FILE_NOT_FOUND"), entry.toString());
        assertTrue(run.path("messages").toString().contains("FILE_NOT_FOUND"));
        assertEquals(2, run.path("roundCount").asInt());
        assertEquals("passed", run.path("review").path("status").asText());
    }

    @Test
    void pauseResumeDoesNotRepeatModelCallOrSideEffect() throws Exception {
        Script first = Script.blocking(toolResponse("call_effect", EFFECT_ALIAS, "{}"));
        actScripts = List.of(first, Script.immediate(finalResponse("副作用工具已执行一次。")));
        reviewScripts = List.of(
                Script.immediate(toolResponse("call_review_sys", "system-info", "{}")),
                Script.immediate(finalResponse("{\"verdict\":\"pass\",\"reason\":\"re-checked\"}")));
        Map<String, Object> body = runBody("执行一次副作用工具并报告结果。",
                List.of(EFFECT_TOOL, "system-info"), limits(5, 3, 2000, 3, 2));
        JsonNode created = create(body);
        String runId = created.path("runId").asText();
        assertTrue(first.entered.await(5, TimeUnit.SECONDS), "stub model was not called");
        JsonNode pausing = postRun("/api/v1/react/runs/" + runId + "/pause", null);
        assertEquals("pausing", pausing.path("status").asText(), pausing.toString());
        first.release();
        JsonNode paused = await(runId, Set.of("paused", "failed", "completed", "canceled", "timeout"), 10000);
        assertEquals("paused", paused.path("status").asText(), paused.toString());
        assertEquals(0, EFFECT_INVOCATIONS.get(), "side-effecting tool ran while run was pausing/paused");
        assertEquals(0, paused.path("toolCallCount").asInt());
        assertEquals("pending", paused.path("toolCalls").get(0).path("status").asText());
        assertEquals(1, ACT_CALLS.get());
        assertEquals(0, REVIEW_CALLS.get());

        // Paused time must not consume the active wall-clock budget (2.2s sleep with a 2s limit).
        Thread.sleep(2200);
        JsonNode stillPaused = MAPPER.readTree(send("GET", "/api/v1/react/runs/" + runId, null).body()).path("run");
        assertEquals("paused", stillPaused.path("status").asText(), stillPaused.toString());

        postOk("/api/v1/react/runs/" + runId + "/resume");
        JsonNode completed = await(runId, Set.of("completed", "failed", "limited", "timeout", "canceled"), 20000);
        assertEquals("completed", completed.path("status").asText(), completed.toString());
        assertEquals(1, EFFECT_INVOCATIONS.get(), "resume must not replay the side-effecting tool");
        assertEquals(1, completed.path("toolCallCount").asInt());
        assertEquals("succeeded", completed.path("toolCalls").get(0).path("status").asText());
        assertEquals(2, ACT_CALLS.get(), "resume must not replay the already-completed model round");
        assertEquals(2, REVIEW_CALLS.get());
        assertEquals(2, completed.path("roundCount").asInt());
        assertTrue(completed.path("review").path("verdict").asText().equals("pass"));
    }

    @Test
    void cancelDuringModelCallStopsBeforePendingSideEffect() throws Exception {
        Script first = Script.blocking(toolResponse("call_effect", EFFECT_ALIAS, "{}"));
        actScripts = List.of(first, Script.immediate(finalResponse("should not be reached")));
        reviewScripts = List.of(Script.immediate(finalResponse("should not be reached")));
        Map<String, Object> body = runBody("执行一次副作用工具并报告结果。",
                List.of(EFFECT_TOOL, "system-info"), limits(5, 3, 30000, 3, 2));
        JsonNode created = create(body);
        String runId = created.path("runId").asText();
        assertTrue(first.entered.await(5, TimeUnit.SECONDS), "stub model was not called");
        JsonNode cancel = postRun("/api/v1/react/runs/" + runId + "/cancel", null);
        assertTrue(Set.of("canceling", "canceled").contains(cancel.path("status").asText()), cancel.toString());
        first.release();
        JsonNode canceled = await(runId, Set.of("canceled", "failed", "completed", "timeout"), 10000);
        assertEquals("canceled", canceled.path("status").asText(), canceled.toString());
        assertEquals("CANCELED", canceled.path("stopReason").asText());
        assertEquals(0, EFFECT_INVOCATIONS.get());
        assertEquals(0, canceled.path("toolCallCount").asInt());
        assertEquals(1, ACT_CALLS.get());
        assertEquals(0, REVIEW_CALLS.get());
        assertTrue(canceled.path("finalAnswer").isNull());
    }

    @Test
    void roundLimitStopsWeakModelWithoutReview() throws Exception {
        actScripts = List.of(
                Script.immediate(toolResponse("call_1", "system-info", "{}")),
                Script.immediate(toolResponse("call_2", "system-info", "{}")),
                Script.immediate(finalResponse("should not be reached")));
        Map<String, Object> body = runBody("一直调用工具直到外部确认，不要自行结束。",
                List.of("system-info"), limits(2, 10, 30000, 3, 2));
        JsonNode run = await(create(body).path("runId").asText(), Set.of("limited", "failed", "completed", "timeout"), 15000);
        assertEquals("limited", run.path("status").asText(), run.toString());
        assertEquals("MAX_ROUNDS", run.path("stopReason").asText());
        assertEquals(2, run.path("roundCount").asInt());
        assertEquals(2, run.path("toolCallCount").asInt());
        assertEquals(2, ACT_CALLS.get());
        assertEquals(0, REVIEW_CALLS.get());
        assertTrue(run.path("finalAnswer").isNull());
    }

    @Test
    void toolBudgetStopsBeforeExecutingPartialSideEffects() throws Exception {
        List<Map<String, Object>> calls = new ArrayList<>();
        calls.add(toolCall("call_effect_a", EFFECT_ALIAS, "{}"));
        calls.add(toolCall("call_effect_b", EFFECT_ALIAS, "{}"));
        calls.add(toolCall("call_effect_c", EFFECT_ALIAS, "{}"));
        actScripts = List.of(Script.immediate(multiToolResponse(calls)));
        Map<String, Object> body = runBody("执行三个副作用工具。",
                List.of(EFFECT_TOOL), limits(4, 2, 30000, 3, 2));
        JsonNode run = await(create(body).path("runId").asText(), Set.of("limited", "failed", "completed", "timeout"), 10000);
        assertEquals("limited", run.path("status").asText(), run.toString());
        assertEquals("MAX_TOOL_CALLS", run.path("stopReason").asText());
        assertEquals(0, EFFECT_INVOCATIONS.get(), "no partial side-effect batch may run when budget is insufficient");
        assertEquals(0, run.path("toolCallCount").asInt());
        assertEquals(3, run.path("toolCalls").size());
        for (JsonNode entry : run.path("toolCalls")) {
            assertEquals("not_executed", entry.path("status").asText());
            assertEquals("REACT_TOOL_LIMIT", entry.path("error").path("code").asText());
        }
        assertEquals(1, ACT_CALLS.get());
    }

    @Test
    void reviewMustRecheckWithReadOnlyToolBeforePassing() throws Exception {
        actScripts = List.of(
                Script.immediate(toolResponse("call_sys", "system-info", "{}")),
                Script.immediate(finalResponse("草稿答案：节点信息已查询。")));
        reviewScripts = List.of(
                Script.immediate(finalResponse("{\"verdict\":\"pass\",\"reason\":\"no tool call yet\"}")),
                Script.immediate(toolResponse("call_recheck", "system-info", "{}")),
                Script.immediate(finalResponse("{\"verdict\":\"pass\",\"reason\":\"fresh read-only re-check done\"}")));
        Map<String, Object> body = runBody("查询系统信息并复核。", List.of("system-info"),
                limits(5, 4, 30000, 3, 2));
        JsonNode run = await(create(body).path("runId").asText(), Set.of("completed", "failed", "timeout", "canceled"), 15000);
        assertEquals("completed", run.path("status").asText(), run.toString());
        assertEquals(3, REVIEW_CALLS.get());
        assertEquals(3, run.path("review").path("roundCount").asInt());
        assertEquals(1, run.path("review").path("toolCallCount").asInt());
        assertEquals("pass", run.path("review").path("verdict").asText());
        assertTrue(run.path("review").path("messages").toString().contains("not re-verified"));
    }

    @Test
    void reviewCanReviseDraftAnswer() throws Exception {
        actScripts = List.of(Script.immediate(finalResponse("草稿：答案可能是错的。")));
        reviewScripts = List.of(Script.immediate(finalResponse(
                "{\"verdict\":\"revise\",\"reason\":\"draft was incomplete\",\"finalAnswer\":\"修订后的最终答案。\"}")));
        Map<String, Object> body = runBody("请直接回答一个概念问题。", List.of(),
                limits(3, 0, 15000, 2, 0));
        JsonNode run = await(create(body).path("runId").asText(), Set.of("completed", "failed", "timeout", "canceled"), 10000);
        assertEquals("completed", run.path("status").asText(), run.toString());
        assertEquals("修订后的最终答案。", run.path("finalAnswer").asText());
        assertEquals("reviewer", run.path("finalAnswerSource").asText());
        assertEquals("revised", run.path("review").path("status").asText());
        assertEquals("revise", run.path("review").path("verdict").asText());
        assertEquals(0, run.path("review").path("toolCallCount").asInt());
    }

    @Test
    void invalidReviewJsonFailsInsteadOfAcceptingUnverifiedDraft() throws Exception {
        actScripts = List.of(Script.immediate(finalResponse("草稿答案。")));
        reviewScripts = List.of(Script.immediate(finalResponse("not a json verdict")));
        Map<String, Object> body = runBody("请直接回答一个概念问题。", List.of(),
                limits(3, 0, 15000, 1, 0));
        JsonNode run = await(create(body).path("runId").asText(), Set.of("completed", "failed", "timeout", "canceled"), 10000);
        assertEquals("failed", run.path("status").asText(), run.toString());
        assertEquals("REVIEW_INVALID", run.path("stopReason").asText());
        assertEquals("invalid", run.path("review").path("status").asText());
        assertTrue(run.path("finalAnswer").isNull());
        assertEquals("草稿答案。", run.path("draftAnswer").asText());
    }

    @Test
    void timeoutInterruptsBlockingModelCallAndDoesNotStartTools() throws Exception {
        Script first = Script.blocking(toolResponse("call_effect", EFFECT_ALIAS, "{}"));
        actScripts = List.of(first);
        Map<String, Object> body = runBody("执行一个会阻塞的模型调用。",
                List.of(EFFECT_TOOL, "system-info"), limits(4, 3, 1000, 2, 1));
        JsonNode created = create(body);
        String runId = created.path("runId").asText();
        assertTrue(first.entered.await(5, TimeUnit.SECONDS), "stub model was not called");
        JsonNode timedOut = await(runId, Set.of("timeout", "failed", "completed", "canceled"), 8000);
        assertEquals("timeout", timedOut.path("status").asText(), timedOut.toString());
        assertEquals("TIMEOUT", timedOut.path("stopReason").asText());
        assertEquals(0, EFFECT_INVOCATIONS.get());
        assertEquals(0, timedOut.path("toolCallCount").asInt());
        assertEquals(1, ACT_CALLS.get());
        first.release();
    }

    @Test
    void requestValidationDefaultsAndControlConflicts() throws Exception {
        Map<String, Object> noGoal = new LinkedHashMap<>();
        HttpResponse<String> missingGoal = send("POST", "/api/v1/react/runs", noGoal);
        assertEquals(400, missingGoal.statusCode(), missingGoal.body());
        assertEquals("REACT_REQUEST_INVALID", MAPPER.readTree(missingGoal.body()).path("error").path("code").asText());

        Map<String, Object> unknownTool = runBody("x", List.of("no.such.tool"), limits(2, 1, 5000, 1, 0));
        HttpResponse<String> badTool = send("POST", "/api/v1/react/runs", unknownTool);
        assertEquals(400, badTool.statusCode(), badTool.body());
        assertEquals("REACT_REQUEST_INVALID", MAPPER.readTree(badTool.body()).path("error").path("code").asText());

        Map<String, Object> invalidLimits = runBody("x", List.of("system-info"), Map.of("maxRounds", 0));
        HttpResponse<String> badLimit = send("POST", "/api/v1/react/runs", invalidLimits);
        assertEquals(400, badLimit.statusCode(), badLimit.body());
        assertEquals("REACT_REQUEST_INVALID", MAPPER.readTree(badLimit.body()).path("error").path("code").asText());

        actScripts = List.of(Script.immediate(finalResponse("done")));
        reviewScripts = List.of(Script.immediate(finalResponse("{\"verdict\":\"pass\",\"reason\":\"ok\"}")));
        Map<String, Object> defaultTools = runBody("请直接回答。", null, limits(2, 2, 10000, 2, 1));
        JsonNode created = create(defaultTools);
        assertTrue(created.path("allowedTools").toString().contains("system-info"));
        assertTrue(created.path("allowedTools").toString().contains("file-read"));
        assertFalse(created.path("allowedTools").toString().contains("command"));
        assertFalse(created.path("allowedTools").toString().contains("test.effect"));
        String runId = created.path("runId").asText();
        await(runId, Set.of("completed", "failed", "timeout", "canceled"), 10000);
        HttpResponse<String> resumeCompleted = send("POST", "/api/v1/react/runs/" + runId + "/resume", null);
        assertEquals(409, resumeCompleted.statusCode(), resumeCompleted.body());
        assertEquals("REACT_RUN_NOT_RESUMABLE", MAPPER.readTree(resumeCompleted.body()).path("error").path("code").asText());
        HttpResponse<String> cancelCompleted = send("POST", "/api/v1/react/runs/" + runId + "/cancel", null);
        assertEquals(200, cancelCompleted.statusCode(), cancelCompleted.body());
        assertEquals("completed", MAPPER.readTree(cancelCompleted.body()).path("run").path("status").asText());
        HttpResponse<String> missing = send("GET", "/api/v1/react/runs/react-does-not-exist", null);
        assertEquals(404, missing.statusCode(), missing.body());
    }

    @Test
    void interruptedRunRecoveryMarksInFlightToolUnknownAndNeverReplaysIt() throws Exception {
        Script first = Script.blocking(toolResponse("call_effect", EFFECT_ALIAS, "{}"));
        actScripts = List.of(first, Script.immediate(finalResponse("中断恢复后的最终回答。")));
        reviewScripts = List.of(
                Script.immediate(toolResponse("call_review_sys", "system-info", "{}")),
                Script.immediate(finalResponse("{\"verdict\":\"pass\",\"reason\":\"rechecked after recovery\"}")));
        Map<String, Object> body = runBody("执行一次副作用工具并报告结果。",
                List.of(EFFECT_TOOL, "system-info"), limits(5, 3, 30000, 3, 2));
        String runId = create(body).path("runId").asText();
        assertTrue(first.entered.await(5, TimeUnit.SECONDS));
        postRun("/api/v1/react/runs/" + runId + "/pause", null);
        first.release();
        JsonNode paused = await(runId, Set.of("paused", "failed", "completed", "canceled", "timeout"), 10000);
        assertEquals("paused", paused.path("status").asText(), paused.toString());
        assertEquals("pending", paused.path("toolCalls").get(0).path("status").asText());

        // Simulate a process dying after the tool was marked running but before its result was persisted.
        Map<String, Object> disk = runStore.load(runId);
        assertNotNull(disk);
        disk.put("status", "running");
        Map<String, Object> entry = (Map<String, Object>) ((List<?>) disk.get("toolCalls")).get(0);
        entry.put("status", "running");
        entry.put("startedAt", java.time.Instant.now().toString());
        runStore.save(disk);

        // A fresh service instance over the same workRoot behaves like the restarted process for persisted state.
        ReActService restarted = new ReActService(modelService, toolRegistry, toolInvocations, runStore,
                executionEventPublisher, springMapper, PROVIDER, FLASH, 8000);
        try {
            restarted.recoverInterruptedRuns();
            JsonNode recovered = MAPPER.readTree(MAPPER.writeValueAsString(restarted.view(runId)));
            assertEquals("interrupted", recovered.path("status").asText(), recovered.toString());
            assertEquals("PROCESS_RESTART", recovered.path("stopReason").asText());
            assertEquals("unknown", recovered.path("toolCalls").get(0).path("status").asText());
            assertEquals("REACT_TOOL_RESULT_UNKNOWN", recovered.path("toolCalls").get(0).path("error").path("code").asText());
            assertTrue(recovered.path("messages").toString().contains("\"role\":\"tool\""), recovered.toString());

            restarted.resumeRun(runId);
            JsonNode completed = await(runId, Set.of("completed", "failed", "limited", "timeout", "canceled"), 20000);
            assertEquals("completed", completed.path("status").asText(), completed.toString());
            assertEquals(0, EFFECT_INVOCATIONS.get(), "recovery must never replay an in-flight side effect");
            assertEquals("unknown", completed.path("toolCalls").get(0).path("status").asText());
            assertEquals(0, completed.path("toolCallCount").asInt());
            assertEquals("中断恢复后的最终回答。", completed.path("finalAnswer").asText());
            assertEquals(2, ACT_CALLS.get());
            assertEquals(2, REVIEW_CALLS.get());
        } finally {
            restarted.shutdown();
        }
    }

    private Map<String, Object> runBody(String goal, List<String> allowedTools, Map<String, Object> limits) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("goal", goal);
        body.put("provider", PROVIDER);
        body.put("model", FLASH);
        if (allowedTools != null) {
            body.put("allowedTools", allowedTools);
        }
        body.put("limits", limits);
        body.put("sessionId", "react-junit");
        return body;
    }

    private Map<String, Object> limits(int maxRounds, int maxToolCalls, long timeoutMs, int maxReviewRounds, int maxReviewToolCalls) {
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("maxRounds", maxRounds);
        limits.put("maxToolCalls", maxToolCalls);
        limits.put("timeoutMs", timeoutMs);
        limits.put("maxReviewRounds", maxReviewRounds);
        limits.put("maxReviewToolCalls", maxReviewToolCalls);
        return limits;
    }

    private void assertLockedRouting(JsonNode round) {
        JsonNode routing = round.path("routing");
        assertEquals("locked", routing.path("status").asText(), round.toString());
        assertEquals("explicit:model-lock", routing.path("router").asText(), round.toString());
        assertEquals(PROVIDER, routing.path("selectedProviderId").asText(), round.toString());
        assertEquals(FLASH, routing.path("selectedModel").asText(), round.toString());
        assertTrue(round.path("callId").asText().startsWith("mc-"));
    }

    private JsonNode create(Map<String, Object> body) throws Exception {
        JsonNode run = postRun("/api/v1/react/runs", body);
        assertEquals("running", run.path("status").asText(), run.toString());
        assertNotNull(run.path("runId").asText(null));
        return run;
    }

    private JsonNode postOk(String path) throws Exception {
        return postRun(path, null);
    }

    private JsonNode postOk(String path, Object body) throws Exception {
        HttpResponse<String> response = send("POST", path, body);
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(response.body());
    }

    private JsonNode postRun(String path, Object body) throws Exception {
        HttpResponse<String> response = send("POST", path, body);
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(response.body()).path("run");
    }

    private JsonNode await(String runId, Set<String> statuses, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> response = send("GET", "/api/v1/react/runs/" + runId, null);
            assertEquals(200, response.statusCode(), response.body());
            last = MAPPER.readTree(response.body()).path("run");
            if (statuses.contains(last.path("status").asText())) {
                return last;
            }
            Thread.sleep(40);
        }
        throw new AssertionError("timed out waiting for " + statuses + " runId=" + runId + " last=" + last);
    }

    private HttpResponse<String> send(String method, String path, Object body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)));
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static final class EffectTool implements ToolProvider {
        private final ToolDescriptor descriptor = new ToolDescriptor(EFFECT_TOOL,
                "测试用副作用工具：记录被真实执行的次数（不会幂等去重）",
                Map.of("type", "object", "properties", Map.of()), ToolKind.sideEffect, 5000, 30000, false);

        @Override
        public ToolDescriptor descriptor() {
            return descriptor;
        }

        @Override
        public ToolResult invoke(ToolInvocation invocation, CancellationToken cancellation) {
            cancellation.throwIfCancelled();
            int count = EFFECT_INVOCATIONS.incrementAndGet();
            return ToolResult.succeeded(Map.of("invocations", count, "idempotencyKey", invocation.idempotencyKey() == null ? "" : invocation.idempotencyKey()));
        }
    }
}
