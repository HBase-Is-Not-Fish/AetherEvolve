package com.zhiyong.HuJing.AetherEvolve.react;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.execution.ExecutionEventDraft;
import com.zhiyong.HuJing.AetherEvolve.execution.ExecutionEventPublisher;
import com.zhiyong.HuJing.AetherEvolve.execution.ExecutionTraceContext;
import com.zhiyong.HuJing.AetherEvolve.model.ModelAttribution;
import com.zhiyong.HuJing.AetherEvolve.model.ModelService;
import com.zhiyong.HuJing.AetherEvolve.plugin.CancellationTokenImpl;
import com.zhiyong.HuJing.AetherEvolve.plugin.ToolInvocationService;
import com.zhiyong.HuJing.AetherEvolve.plugin.ToolRegistry;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelChoice;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelResponse;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelToolCall;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolKind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Minimal bounded ReAct runner. A model is invoked with the host's registered tools; the host executes each requested
 * tool through the existing ToolInvocationService, feeds observations back, and loops until a final answer or a hard
 * budget is reached. The final answer is then independently re-checked by a review phase using read-only tools.
 *
 * <p>The runner is model-agnostic: the provider and model are fixed for the lifetime of a run and every model call is
 * an explicit locked call (no Auto routing, no automatic fallback/retry to another model). A weak model cannot loop
 * forever: rounds, tool attempts, active wall-clock time and review budgets are finite. Pause takes effect at safe
 * points, cancellation interrupts the current model/tool call, and a paused/interrupted run resumes from persisted
 * messages and tool records without replaying completed tool effects.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-30
 */
@Service
public class ReActService {
    private static final Logger log = LoggerFactory.getLogger(ReActService.class);
    private static final Set<String> TERMINAL = Set.of("completed", "limited", "timeout", "failed", "canceled");
    private static final Set<String> RESUMABLE = Set.of("paused", "interrupted");
    private static final Set<String> ACTIVE = Set.of("running", "pausing", "canceling");
    private static final String ACT = "act";
    private static final String REVIEW = "review";
    private static final String ACT_SYSTEM_PROMPT = """
            You are the AetherEvolve ReAct agent. Solve the user's goal by reasoning and by using the provided tools when needed.
            Rules:
            1. Never invent tool results, file contents, versions, or command output. Base factual claims on tool observations from this conversation.
            2. Call tools with valid JSON arguments. You may call several tools in one response if needed.
            3. If a tool fails, times out, is rejected, or returns an error, read the error and decide the next step honestly.
            4. When you have enough evidence, stop calling tools and give a concise final answer that directly answers the goal.
            5. If the goal cannot be completed with the allowed tools or within the limits, say so clearly instead of guessing.
            6. Be careful with side-effecting tools: do not repeat an operation with the same intended effect unless the evidence shows the previous attempt failed.
            The final answer will be independently reviewed for correctness before it is accepted. Answer in the same language as the user's goal.
            """;
    private static final String REVIEW_SYSTEM_PROMPT = """
            You are the final verification reviewer for an AetherEvolve ReAct run.
            A draft final answer was produced, but the live environment may have changed since earlier tool observations were recorded.
            You must independently re-check the draft using the provided read-only tools before accepting it. Do not modify the environment.
            Rules:
            1. If tools are provided, use them to re-observe any environment-dependent facts in the draft. Do not trust the draft or stale observations blindly.
            2. Never invent tool results. If a re-check fails or the draft is wrong or incomplete, revise the draft.
            3. When ready, reply with exactly one JSON object and nothing else:
               {"verdict":"pass","reason":"..."} if the draft is correct after your re-check;
               {"verdict":"revise","reason":"...","finalAnswer":"<complete corrected final answer>"} if it is not.
            4. The finalAnswer for a revision must be complete and must answer the original goal directly. Do not wrap the JSON in Markdown fences.
            """;
    private static final String REVIEW_FORMAT_FEEDBACK = """
            Your previous response was not a valid JSON verdict. Reply with exactly one JSON object and nothing else:
            {"verdict":"pass","reason":"..."} or {"verdict":"revise","reason":"...","finalAnswer":"..."}.
            """;
    private static final String REVIEW_RECHECK_FEEDBACK = """
            You have not re-verified the live environment with a read-only tool. Use at least one provided read-only tool now,
            read its observation, and then reply with only the required JSON verdict object.
            """;

    private final ModelService models;
    private final ToolRegistry toolRegistry;
    private final ToolInvocationService toolInvocations;
    private final ReActRunStore store;
    private final ExecutionEventPublisher executionEvents;
    private final ObjectMapper mapper;
    private final String defaultProvider;
    private final String defaultModel;
    private final int maxObservationChars;
    private final Map<String, RunRuntime> runtimes = new ConcurrentHashMap<>();
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "aether-react-watchdog");
        thread.setDaemon(true);
        return thread;
    });
    private volatile boolean shuttingDown;

    public ReActService(ModelService models, ToolRegistry toolRegistry, ToolInvocationService toolInvocations,
                        ReActRunStore store, ExecutionEventPublisher executionEvents, ObjectMapper mapper,
                        @Value("${aether.react.default-provider:basalt-local}") String defaultProvider,
                        @Value("${aether.react.default-model:Qwen3.8-Flash-Next}") String defaultModel,
                        @Value("${aether.react.max-observation-chars:8000}") int maxObservationChars) {
        this.models = models;
        this.toolRegistry = toolRegistry;
        this.toolInvocations = toolInvocations;
        this.store = store;
        this.executionEvents = executionEvents;
        this.mapper = mapper;
        this.defaultProvider = defaultProvider == null || defaultProvider.isBlank() ? "basalt-local" : defaultProvider.trim();
        this.defaultModel = defaultModel == null || defaultModel.isBlank() ? "Qwen3.8-Flash-Next" : defaultModel.trim();
        this.maxObservationChars = maxObservationChars < 512 ? 8000 : maxObservationChars;
    }

    private static final class StopLoop extends RuntimeException {
        private static final StopLoop INSTANCE = new StopLoop();

        private StopLoop() {
            super(null, null, false, false);
        }
    }

    private static final class RunRuntime {
        private final String runId;
        private final Object lock = new Object();
        private final Map<String, Object> state;
        private final CancellationTokenImpl token = new CancellationTokenImpl();
        private volatile Thread worker;
        private volatile ScheduledFuture<?> timeoutFuture;
        private volatile boolean pauseRequested;
        private volatile boolean cancelRequested;
        private volatile boolean timeoutRequested;
        private volatile boolean shutdownRequested;
        private long accountedElapsedMs;
        private long segmentStartedAtMs;

        private RunRuntime(String runId, Map<String, Object> state) {
            this.runId = runId;
            this.state = state;
            this.accountedElapsedMs = numberLong(state.get("elapsedMs"), 0L);
        }
    }

    private record ToolSelection(List<String> allowed, LinkedHashMap<String, String> aliases) {
    }

    @PostConstruct
    void recoverInterruptedRuns() {
        for (Map<String, Object> state : store.listAll()) {
            String status = text(state.get("status"));
            if (status == null || !ACTIVE.contains(status)) {
                continue;
            }
            try {
                normalizeAfterInterruption(state);
                if ("canceling".equals(status)) {
                    finishRecoveredCanceled(state);
                } else {
                    state.put("status", "interrupted");
                    state.put("stopReason", "PROCESS_RESTART");
                    state.put("error", error("REACT_PROCESS_RESTART", "进程在运行中退出；可恢复运行，已完成工具不会重放", false));
                    state.put("interruptedAt", Instant.now().toString());
                    if (state.get("review") instanceof Map<?, ?> review && "running".equals(text(review.get("status")))) {
                        // Keep review.status=running; top-level status identifies the interruption.
                    }
                    saveRaw(state);
                    log.warn("react.run.interrupted runId={} phase={}", state.get("runId"), state.get("phase"));
                }
            } catch (Exception exception) {
                log.warn("react.run.recovery_failed runId={} reason={}", state.get("runId"), exception.toString());
            }
        }
    }

    private void finishRecoveredCanceled(Map<String, Object> state) {
        state.put("status", "canceled");
        state.put("stopReason", "CANCELED");
        state.put("error", error("REACT_PROCESS_RESTART_CANCELED", "进程退出时取消请求尚未完成；运行已终止", false));
        state.put("endedAt", Instant.now().toString());
        if (state.get("review") instanceof Map<?, ?> rawReview) {
            Map<String, Object> review = asMap(rawReview);
            if ("running".equals(text(review.get("status")))) {
                review.put("status", "aborted");
            }
        }
        saveRaw(state);
    }

    private void normalizeAfterInterruption(Map<String, Object> state) {
        for (boolean reviewPhase : new boolean[]{false, true}) {
            Map<String, Object> phase = phaseState(state, reviewPhase);
            List<Object> messages = list(phase, "messages");
            List<Object> toolCalls = list(phase, "toolCalls");
            for (Object item : toolCalls) {
                Map<String, Object> entry = asMap(item);
                if ("running".equals(text(entry.get("status")))) {
                    entry.put("status", "unknown");
                    entry.put("ok", false);
                    entry.put("invoked", true);
                    entry.put("error", error("REACT_TOOL_RESULT_UNKNOWN",
                            "进程在工具调用期间退出，结果未知；为避免重复副作用不会自动重试", false));
                    entry.put("finishedAt", Instant.now().toString());
                    if (!entry.containsKey("observation") || text(entry.get("observation")) == null) {
                        entry.put("observation", observation(entry));
                    }
                    appendToolMessageIfAbsent(messages, entry);
                }
            }
            List<Object> rounds = list(phase, "rounds");
            rounds.removeIf(item -> {
                Map<String, Object> round = asMap(item);
                if (!"running".equals(text(round.get("status")))) {
                    return false;
                }
                if (round.get("assistant") == null) {
                    return true;
                }
                round.put("status", "completed");
                return false;
            });
            phase.put("roundCount", rounds.size());
        }
        Map<String, Object> review = asMap(state.get("review"));
        review.put("roundCount", list(review, "rounds").size());
    }

    public Map<String, Object> createRun(Map<String, Object> body) {
        if (body == null) {
            throw invalid("request不能为空");
        }
        String goal = text(body.get("goal"));
        if (goal == null || goal.isBlank()) {
            throw invalid("goal不能为空");
        }
        if (goal.length() > 20_000) {
            throw invalid("goal过长（最多20000字符）");
        }
        String provider = text(body.get("provider"));
        String model = text(body.get("model"));
        provider = provider == null ? defaultProvider : provider;
        model = model == null ? defaultModel : model;
        ReActLimits limits = ReActLimits.from(body.get("limits"));
        ToolSelection selection = selectTools(body.containsKey("allowedTools") ? body.get("allowedTools") : null);
        String sessionId = text(body.get("sessionId"));
        String runId = "react-" + UUID.randomUUID();
        String now = Instant.now().toString();

        Map<String, Object> review = new LinkedHashMap<>();
        review.put("status", "not_started");
        review.put("verdict", null);
        review.put("reason", null);
        review.put("recheckPossible", reviewTools(selection.aliases()).size() > 0);
        review.put("availableTools", reviewTools(selection.aliases()));
        review.put("roundCount", 0);
        review.put("toolCallCount", 0);
        review.put("messages", new ArrayList<>());
        review.put("rounds", new ArrayList<>());
        review.put("toolCalls", new ArrayList<>());

        Map<String, Object> state = new LinkedHashMap<>();
        state.put("schemaVersion", 1);
        state.put("runId", runId);
        state.put("status", "running");
        state.put("phase", ACT);
        state.put("goal", goal);
        state.put("providerId", provider);
        state.put("model", model);
        state.put("sessionId", sessionId);
        state.put("caller", "AetherEvolve");
        state.put("limits", limits.toMap());
        state.put("allowedTools", selection.allowed());
        state.put("toolAliases", selection.aliases());
        state.put("roundCount", 0);
        state.put("toolCallCount", 0);
        state.put("rounds", new ArrayList<>());
        state.put("toolCalls", new ArrayList<>());
        state.put("messages", initialActMessages(goal));
        state.put("draftAnswer", null);
        state.put("finalAnswer", null);
        state.put("finalAnswerSource", null);
        state.put("stopReason", null);
        state.put("error", null);
        state.put("review", review);
        state.put("createdAt", now);
        state.put("startedAt", now);
        state.put("updatedAt", now);
        state.put("endedAt", null);
        state.put("elapsedMs", 0L);
        state.put("eventSeq", 0);
        saveRaw(state);

        RunRuntime runtime = new RunRuntime(runId, state);
        runtimes.put(runId, runtime);
        try {
            startRuntime(runtime, false);
        } catch (RuntimeException exception) {
            runtimes.remove(runId, runtime);
            throw exception;
        }
        return view(runId);
    }

    private List<Object> initialActMessages(String goal) {
        List<Object> messages = new ArrayList<>();
        messages.add(message("system", ACT_SYSTEM_PROMPT));
        messages.add(message("user", goal));
        return messages;
    }

    private ToolSelection selectTools(Object rawAllowed) {
        List<String> allowed = new ArrayList<>();
        if (rawAllowed == null) {
            for (ToolRegistry.Entry entry : toolRegistry.all()) {
                if (entry.provider().descriptor().kind() == ToolKind.read) {
                    allowed.add(entry.name());
                }
            }
        } else {
            if (!(rawAllowed instanceof List<?> list)) {
                throw invalid("allowedTools必须是字符串数组");
            }
            LinkedHashSet<String> unique = new LinkedHashSet<>();
            for (Object item : list) {
                if (!(item instanceof String name) || name.isBlank()) {
                    throw invalid("allowedTools条目必须是非空字符串");
                }
                if (toolRegistry.find(name.trim()) == null) {
                    throw invalid("未知工具: " + name);
                }
                unique.add(name.trim());
            }
            allowed.addAll(unique);
        }
        LinkedHashMap<String, String> aliases = new LinkedHashMap<>();
        Set<String> used = new HashSet<>();
        for (String actual : allowed) {
            String base = actual.replaceAll("[^A-Za-z0-9_-]", "_");
            if (base.isEmpty()) {
                base = "tool";
            }
            if (base.length() > 64) {
                base = base.substring(0, 64);
            }
            String alias = base;
            int suffix = 2;
            while (!used.add(alias)) {
                String tail = "_" + suffix++;
                alias = base.substring(0, Math.max(1, Math.min(base.length(), 64 - tail.length()))) + tail;
            }
            aliases.put(alias, actual);
        }
        return new ToolSelection(allowed, aliases);
    }

    private List<String> reviewTools(LinkedHashMap<String, String> aliases) {
        List<String> result = new ArrayList<>();
        for (Map.Entry<String, String> entry : aliases.entrySet()) {
            ToolRegistry.Entry registered = toolRegistry.find(entry.getValue());
            if (registered != null && registered.provider().descriptor().kind() == ToolKind.read) {
                result.add(entry.getKey());
            }
        }
        return result;
    }

    private void startRuntime(RunRuntime runtime, boolean resumed) {
        synchronized (runtime.lock) {
            Map<String, Object> state = runtime.state;
            String current = text(state.get("status"));
            if (TERMINAL.contains(current)) {
                return;
            }
            if (!resumed && !"running".equals(current)) {
                throw conflict("REACT_RUN_NOT_STARTABLE", "运行状态不允许启动: " + current);
            }
            runtime.pauseRequested = false;
            runtime.cancelRequested = false;
            runtime.timeoutRequested = false;
            runtime.shutdownRequested = false;
            runtime.accountedElapsedMs = numberLong(state.get("elapsedMs"), 0L);
            runtime.segmentStartedAtMs = System.currentTimeMillis();
            state.put("status", "running");
            state.put("updatedAt", now());
            if (resumed) {
                state.put("error", null);
                state.put("stopReason", null);
                state.put("pausedAt", null);
                state.put("interruptedAt", null);
            }
            if (state.get("startedAt") == null) {
                state.put("startedAt", now());
            }
            publishEventLocked(runtime, resumed ? "resumed" : "started", null);
            saveLocked(runtime);
            long remaining = Math.max(1L, limitsOf(state).timeoutMs() - currentElapsedMs(runtime));
            cancelTimeout(runtime);
            runtime.timeoutFuture = watchdog.schedule(() -> timeoutRuntime(runtime), remaining, TimeUnit.MILLISECONDS);
            Thread thread = Thread.ofVirtual().name("aether-react-" + runtime.runId).unstarted(() -> execute(runtime));
            runtime.worker = thread;
            thread.start();
        }
    }

    private void execute(RunRuntime runtime) {
        try {
            while (true) {
                checkStop(runtime);
                String phase;
                synchronized (runtime.lock) {
                    phase = text(runtime.state.get("phase"));
                }
                if (ACT.equals(phase)) {
                    processPendingTools(runtime, false);
                    checkStop(runtime);
                    Map<String, Object> roundToRun = null;
                    synchronized (runtime.lock) {
                        Map<String, Object> state = runtime.state;
                        List<Object> rounds = list(state, "rounds");
                        if (!rounds.isEmpty()) {
                            Map<String, Object> last = asMap(rounds.get(rounds.size() - 1));
                            Map<String, Object> assistant = asMap(last.get("assistant"));
                            if (assistant != null && list(assistant, "toolCalls").isEmpty()) {
                                String draft = text(assistant.get("content"));
                                if (draft == null || draft.isBlank()) {
                                    finishLocked(runtime, "failed", "EMPTY_FINAL_ANSWER",
                                            error("REACT_EMPTY_FINAL_ANSWER", "模型返回空最终回答", false));
                                    throw StopLoop.INSTANCE;
                                }
                                state.put("draftAnswer", draft);
                                state.put("phase", REVIEW);
                                initializeReviewLocked(runtime);
                                saveLocked(runtime);
                                continue;
                            }
                        }
                        if (rounds.size() >= limitsOf(state).maxRounds()) {
                            finishLocked(runtime, "limited", "MAX_ROUNDS",
                                    error("REACT_MAX_ROUNDS", "达到最大模型轮次仍未得到最终回答", false));
                            throw StopLoop.INSTANCE;
                        }
                        roundToRun = newRound(runtime, false);
                        saveLocked(runtime);
                    }
                    performModelCall(runtime, false, roundToRun);
                } else if (REVIEW.equals(phase)) {
                    processPendingTools(runtime, true);
                    checkStop(runtime);
                    Map<String, Object> roundToRun;
                    synchronized (runtime.lock) {
                        Map<String, Object> state = runtime.state;
                        Map<String, Object> review = asMap(state.get("review"));
                        List<Object> rounds = list(review, "rounds");
                        if (rounds.size() >= limitsOf(state).maxReviewRounds()) {
                            finishLocked(runtime, "failed", "REVIEW_ROUNDS_EXHAUSTED",
                                    error("REACT_REVIEW_LIMIT", "复核达到最大轮次仍未给出有效结论", false));
                            throw StopLoop.INSTANCE;
                        }
                        roundToRun = newRound(runtime, true);
                        saveLocked(runtime);
                    }
                    performModelCall(runtime, true, roundToRun);
                } else {
                    finishLocked(runtime, "failed", "INTERNAL_ERROR",
                            error("REACT_INVALID_PHASE", "运行阶段无效: " + phase, false));
                    throw StopLoop.INSTANCE;
                }
            }
        } catch (StopLoop ignored) {
            // Terminal/paused state was already persisted by the control handler.
        } catch (Throwable throwable) {
            log.error("react.run.worker_failed runId={}", runtime.runId, throwable);
            synchronized (runtime.lock) {
                if (!TERMINAL.contains(text(runtime.state.get("status")))) {
                    try {
                        finishLocked(runtime, "failed", "INTERNAL_ERROR",
                                error("REACT_INTERNAL_ERROR", throwable.getClass().getSimpleName() + ": " + messageOf(throwable), false));
                    } catch (Exception saveFailure) {
                        log.error("react.run.persist_terminal_failed runId={}", runtime.runId, saveFailure);
                    }
                }
            }
        } finally {
            cancelTimeout(runtime);
            runtime.worker = null;
            runtimes.remove(runtime.runId, runtime);
            Thread.interrupted();
        }
    }

    private Map<String, Object> newRound(RunRuntime runtime, boolean reviewPhase) {
        Map<String, Object> state = runtime.state;
        Map<String, Object> phase = phaseState(state, reviewPhase);
        List<Object> rounds = list(phase, "rounds");
        Map<String, Object> round = new LinkedHashMap<>();
        round.put("round", rounds.size() + 1);
        round.put("phase", reviewPhase ? REVIEW : ACT);
        round.put("status", "running");
        round.put("callId", null);
        round.put("providerId", state.get("providerId"));
        round.put("model", state.get("model"));
        round.put("assistant", null);
        round.put("usage", null);
        round.put("routing", null);
        round.put("durationMs", null);
        round.put("error", null);
        round.put("startedAt", now());
        round.put("endedAt", null);
        rounds.add(round);
        phase.put("roundCount", rounds.size());
        return round;
    }

    private void performModelCall(RunRuntime runtime, boolean reviewPhase, Map<String, Object> round) {
        Map<String, Object> state;
        String provider;
        String model;
        List<Object> messagesCopy;
        List<Map<String, Object>> toolSchemas;
        String callId;
        String sessionId;
        synchronized (runtime.lock) {
            state = runtime.state;
            provider = text(state.get("providerId"));
            model = text(state.get("model"));
            sessionId = text(state.get("sessionId"));
            Map<String, Object> phase = phaseState(state, reviewPhase);
            messagesCopy = new ArrayList<>(list(phase, "messages"));
            toolSchemas = toolSchemas(runtime, reviewPhase);
            callId = ModelService.newCallId();
            round.put("callId", callId);
            saveLocked(runtime);
        }
        long started = System.currentTimeMillis();
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("messages", messagesCopy);
            if (!toolSchemas.isEmpty()) {
                body.put("tools", toolSchemas);
            }
            body.put("stream", false);
            ModelAttribution attribution = new ModelAttribution(runtime.runId, sessionId, "react", "AetherEvolve");
            ModelService.ChatExecution execution = models.chat(body, provider, null, runtime.token, callId, attribution);
            long durationMs = System.currentTimeMillis() - started;
            checkAbort(runtime);
            synchronized (runtime.lock) {
                Map<String, Object> phase = phaseState(runtime.state, reviewPhase);
                ModelResponse response = execution.response();
                Map<String, Object> assistant = new LinkedHashMap<>();
                List<Object> storedToolCalls = new ArrayList<>();
                List<Map<String, Object>> openAiToolCalls = new ArrayList<>();
                String content = null;
                String reasoning = null;
                String finishReason = null;
                if (response != null && !response.choices().isEmpty()) {
                    ModelChoice choice = response.choices().get(0);
                    content = choice.content();
                    reasoning = choice.reasoningContent();
                    finishReason = choice.finishReason();
                    Set<String> seenIds = new HashSet<>();
                    int index = 0;
                    for (ModelToolCall toolCall : choice.toolCalls()) {
                        index++;
                        String id = text(toolCall.id());
                        if (id == null || !seenIds.add(id)) {
                            id = "call_r" + round.get("round") + "_" + index;
                            while (!seenIds.add(id)) {
                                id = id + "_" + index;
                            }
                        }
                        String functionName = text(toolCall.name());
                        String argumentsJson = toolCall.argumentsJson();
                        Map<String, Object> stored = new LinkedHashMap<>();
                        stored.put("id", id);
                        stored.put("type", toolCall.type());
                        stored.put("name", functionName);
                        stored.put("argumentsJson", argumentsJson);
                        storedToolCalls.add(stored);
                        Map<String, Object> function = new LinkedHashMap<>();
                        function.put("name", functionName);
                        function.put("arguments", argumentsJson);
                        Map<String, Object> openAiCall = new LinkedHashMap<>();
                        openAiCall.put("id", id);
                        openAiCall.put("type", "function");
                        openAiCall.put("function", function);
                        openAiToolCalls.add(openAiCall);
                    }
                }
                assistant.put("content", content);
                assistant.put("reasoning", reasoning);
                assistant.put("finishReason", finishReason);
                assistant.put("toolCalls", storedToolCalls);
                round.put("assistant", assistant);
                round.put("status", "completed");
                round.put("routing", execution.routing());
                round.put("usage", response == null || response.usage() == null ? null : asMap(mapper.convertValue(response.usage(), LinkedHashMap.class)));
                round.put("durationMs", durationMs);
                round.put("endedAt", now());
                String actualProvider = text(runtime.state.get("providerId"));
                if (execution.routing() != null) {
                    String selected = text(execution.routing().get("selectedProviderId"));
                    String selectedModel = text(execution.routing().get("selectedModel"));
                    if (selected != null) {
                        actualProvider = selected;
                    }
                    if (selectedModel != null) {
                        round.put("actualModel", selectedModel);
                    }
                }
                round.put("actualProviderId", actualProvider);
                Map<String, Object> assistantMessage = new LinkedHashMap<>();
                assistantMessage.put("role", "assistant");
                assistantMessage.put("content", content);
                if (!openAiToolCalls.isEmpty()) {
                    assistantMessage.put("tool_calls", openAiToolCalls);
                }
                list(phase, "messages").add(assistantMessage);

                if (storedToolCalls.isEmpty()) {
                    if (reviewPhase) {
                        handleReviewFinalLocked(runtime, round, content);
                        saveLocked(runtime);
                        return;
                    }
                    if (content == null || content.isBlank()) {
                        finishLocked(runtime, "failed", "EMPTY_FINAL_ANSWER",
                                error("REACT_EMPTY_FINAL_ANSWER", "模型返回空最终回答", false));
                        throw StopLoop.INSTANCE;
                    }
                    runtime.state.put("draftAnswer", content);
                    runtime.state.put("phase", REVIEW);
                    initializeReviewLocked(runtime);
                    saveLocked(runtime);
                    return;
                }

                int used = numberInt(phase.get("toolCallCount"), 0);
                int limit = reviewPhase ? limitsOf(runtime.state).maxReviewToolCalls() : limitsOf(runtime.state).maxToolCalls();
                if (used + storedToolCalls.size() > limit) {
                    createNotExecutedEntries(runtime, reviewPhase, round, storedToolCalls, "REACT_TOOL_LIMIT",
                            "工具预算不足，未执行本轮任何工具调用");
                    saveLocked(runtime);
                    if (reviewPhase) {
                        finishLocked(runtime, "failed", "REVIEW_TOOL_BUDGET_EXHAUSTED",
                                error("REACT_REVIEW_TOOL_LIMIT", "复核工具预算不足，结果未通过复核", false));
                    } else {
                        finishLocked(runtime, "limited", "MAX_TOOL_CALLS",
                                error("REACT_MAX_TOOL_CALLS", "达到最大工具调用数，运行已受限停止", false));
                    }
                    throw StopLoop.INSTANCE;
                }
                createPendingEntries(runtime, reviewPhase, round, storedToolCalls);
                saveLocked(runtime);
            }
        } catch (StopLoop stop) {
            throw stop;
        } catch (Exception exception) {
            try {
                checkAbort(runtime);
            } catch (StopLoop stop) {
                throw stop;
            }
            Map<String, Object> failure = error("REACT_MODEL_FAILED",
                    exception instanceof ApiException api ? api.code() + ": " + api.getMessage() : messageOf(exception), false);
            synchronized (runtime.lock) {
                round.put("status", "failed");
                round.put("error", failure);
                round.put("durationMs", System.currentTimeMillis() - started);
                round.put("endedAt", now());
                finishLocked(runtime, "failed", "MODEL_ERROR", failure);
            }
            throw StopLoop.INSTANCE;
        }
    }

    private void createPendingEntries(RunRuntime runtime, boolean reviewPhase, Map<String, Object> round,
                                      List<Object> storedToolCalls) {
        Map<String, Object> phase = phaseState(runtime.state, reviewPhase);
        List<Object> entries = list(phase, "toolCalls");
        LinkedHashMap<String, String> aliases = asAliasMap(runtime.state.get("toolAliases"));
        for (Object item : storedToolCalls) {
            Map<String, Object> call = asMap(item);
            String functionName = text(call.get("name"));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("entryId", "rtc-" + UUID.randomUUID());
            entry.put("phase", reviewPhase ? REVIEW : ACT);
            entry.put("round", round.get("round"));
            entry.put("modelToolCallId", call.get("id"));
            entry.put("functionName", functionName);
            entry.put("toolName", aliases.get(functionName));
            entry.put("argumentsJson", call.get("argumentsJson"));
            entry.put("status", "pending");
            entry.put("ok", false);
            entry.put("invoked", false);
            entry.put("observation", null);
            entries.add(entry);
        }
    }

    private void createNotExecutedEntries(RunRuntime runtime, boolean reviewPhase, Map<String, Object> round,
                                          List<Object> storedToolCalls, String errorCode, String message) {
        Map<String, Object> phase = phaseState(runtime.state, reviewPhase);
        List<Object> entries = list(phase, "toolCalls");
        LinkedHashMap<String, String> aliases = asAliasMap(runtime.state.get("toolAliases"));
        for (Object item : storedToolCalls) {
            Map<String, Object> call = asMap(item);
            String functionName = text(call.get("name"));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("entryId", "rtc-" + UUID.randomUUID());
            entry.put("phase", reviewPhase ? REVIEW : ACT);
            entry.put("round", round.get("round"));
            entry.put("modelToolCallId", call.get("id"));
            entry.put("functionName", functionName);
            entry.put("toolName", aliases.get(functionName));
            entry.put("argumentsJson", call.get("argumentsJson"));
            entry.put("status", "not_executed");
            entry.put("ok", false);
            entry.put("invoked", false);
            entry.put("error", error(errorCode, message, false));
            entry.put("observation", null);
            entries.add(entry);
        }
    }

    private void initializeReviewLocked(RunRuntime runtime) {
        Map<String, Object> state = runtime.state;
        Map<String, Object> review = asMap(state.get("review"));
        review.put("status", "running");
        review.put("verdict", null);
        review.put("reason", null);
        review.put("roundCount", 0);
        review.put("toolCallCount", 0);
        review.put("rounds", new ArrayList<>());
        review.put("toolCalls", new ArrayList<>());
        List<Object> messages = new ArrayList<>();
        messages.add(message("system", REVIEW_SYSTEM_PROMPT));
        messages.add(message("user", reviewUserPrompt(state)));
        review.put("messages", messages);
        review.put("recheckPossible", !reviewTools(asAliasMap(state.get("toolAliases"))).isEmpty());
    }

    private String reviewUserPrompt(Map<String, Object> state) {
        StringBuilder builder = new StringBuilder();
        builder.append("Original goal:\n").append(text(state.get("goal"))).append("\n\n");
        builder.append("Draft final answer:\n").append(text(state.get("draftAnswer"))).append("\n\n");
        builder.append("Tool evidence from the acting phase (observations may be stale because the environment can change):\n");
        List<Object> entries = list(state, "toolCalls");
        if (entries.isEmpty()) {
            builder.append("(no tools were used during the acting phase)\n");
        } else {
            int remaining = 24_000;
            for (Object item : entries) {
                Map<String, Object> entry = asMap(item);
                String observationText = text(entry.get("observation"));
                if (observationText == null) {
                    observationText = "(no observation)";
                }
                if (observationText.length() > 4000) {
                    observationText = observationText.substring(0, 4000) + "...[truncated]";
                }
                if (remaining <= 0) {
                    builder.append("...[further tool evidence omitted]...\n");
                    break;
                }
                String block = "### tool " + (entry.get("toolName") == null ? entry.get("functionName") : entry.get("toolName"))
                        + " (round " + entry.get("round") + ", " + entry.get("status") + ")\n"
                        + "arguments: " + String.valueOf(entry.get("argumentsJson")) + "\n"
                        + "observation: " + observationText + "\n\n";
                if (block.length() > remaining) {
                    block = block.substring(0, remaining) + "...[truncated]\n\n";
                }
                builder.append(block);
                remaining -= block.length();
            }
        }
        builder.append("Re-check any environment-dependent claim with the provided read-only tools before accepting or revising the draft. ");
        builder.append("Return only the required JSON object.");
        return builder.toString();
    }

    private void handleReviewFinalLocked(RunRuntime runtime, Map<String, Object> round, String content) {
        Map<String, Object> state = runtime.state;
        Map<String, Object> review = asMap(state.get("review"));
        boolean actUsedTools = anyInvoked(list(state, "toolCalls"));
        boolean recheckPossible = Boolean.TRUE.equals(review.get("recheckPossible"));
        if (limitsOf(state).requireReviewRecheck() && actUsedTools && recheckPossible && !anyInvoked(list(review, "toolCalls"))) {
            list(review, "messages").add(message("user", REVIEW_RECHECK_FEEDBACK));
            if (list(review, "rounds").size() >= limitsOf(state).maxReviewRounds()) {
                review.put("status", "failed");
                finishLocked(runtime, "failed", "REVIEW_RECHECK_REQUIRED",
                        error("REACT_REVIEW_RECHECK_REQUIRED", "复核未使用只读工具重新核对环境，不能接受结果", false));
                throw StopLoop.INSTANCE;
            }
            return;
        }
        JsonNode verdict = extractReviewVerdict(content);
        if (verdict == null) {
            list(review, "messages").add(message("user", REVIEW_FORMAT_FEEDBACK));
            if (list(review, "rounds").size() >= limitsOf(state).maxReviewRounds()) {
                review.put("status", "invalid");
                finishLocked(runtime, "failed", "REVIEW_INVALID",
                        error("REACT_REVIEW_INVALID", "复核未返回合法 JSON 结论", false));
                throw StopLoop.INSTANCE;
            }
            return;
        }
        String decision = text(verdict.path("verdict").asText(null));
        String reason = text(verdict.path("reason").asText(null));
        if ("pass".equals(decision)) {
            review.put("status", "passed");
            review.put("verdict", "pass");
            review.put("reason", reason);
            state.put("finalAnswer", state.get("draftAnswer"));
            state.put("finalAnswerSource", "assistant");
            finishLocked(runtime, "completed", "FINAL_ANSWER", null);
            throw StopLoop.INSTANCE;
        }
        if ("revise".equals(decision)) {
            String revised = text(verdict.path("finalAnswer").asText(null));
            if (revised == null || revised.isBlank()) {
                list(review, "messages").add(message("user", REVIEW_FORMAT_FEEDBACK));
                if (list(review, "rounds").size() >= limitsOf(state).maxReviewRounds()) {
                    review.put("status", "invalid");
                    finishLocked(runtime, "failed", "REVIEW_INVALID",
                            error("REACT_REVIEW_INVALID", "复核要求修订但未给出完整 finalAnswer", false));
                    throw StopLoop.INSTANCE;
                }
                return;
            }
            review.put("status", "revised");
            review.put("verdict", "revise");
            review.put("reason", reason);
            state.put("finalAnswer", revised);
            state.put("finalAnswerSource", "reviewer");
            finishLocked(runtime, "completed", "FINAL_ANSWER", null);
            throw StopLoop.INSTANCE;
        }
        list(review, "messages").add(message("user", REVIEW_FORMAT_FEEDBACK));
        if (list(review, "rounds").size() >= limitsOf(state).maxReviewRounds()) {
            review.put("status", "invalid");
            finishLocked(runtime, "failed", "REVIEW_INVALID",
                    error("REACT_REVIEW_INVALID", "复核 verdict 必须是 pass 或 revise", false));
            throw StopLoop.INSTANCE;
        }
    }

    private JsonNode extractReviewVerdict(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String text = content.trim();
        JsonNode direct = parseObject(text);
        if (direct != null) {
            return direct;
        }
        for (int start = text.indexOf('{'); start >= 0; start = text.indexOf('{', start + 1)) {
            int depth = 0;
            boolean inString = false;
            boolean escaped = false;
            for (int index = start; index < text.length(); index++) {
                char ch = text.charAt(index);
                if (inString) {
                    if (escaped) {
                        escaped = false;
                    } else if (ch == '\\') {
                        escaped = true;
                    } else if (ch == '"') {
                        inString = false;
                    }
                    continue;
                }
                if (ch == '"') {
                    inString = true;
                } else if (ch == '{') {
                    depth++;
                } else if (ch == '}') {
                    depth--;
                    if (depth == 0) {
                        JsonNode parsed = parseObject(text.substring(start, index + 1));
                        if (parsed != null) {
                            return parsed;
                        }
                        break;
                    }
                }
            }
        }
        return null;
    }

    private JsonNode parseObject(String text) {
        try {
            JsonNode node = mapper.readTree(text);
            return node != null && node.isObject() ? node : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void processPendingTools(RunRuntime runtime, boolean reviewPhase) {
        while (true) {
            checkStop(runtime);
            Map<String, Object> entry;
            Map<String, Object> phase;
            synchronized (runtime.lock) {
                phase = phaseState(runtime.state, reviewPhase);
                entry = null;
                for (Object item : list(phase, "toolCalls")) {
                    Map<String, Object> candidate = asMap(item);
                    if ("pending".equals(text(candidate.get("status")))) {
                        entry = candidate;
                        break;
                    }
                }
                if (entry == null) {
                    return;
                }
                entry.put("status", "running");
                entry.put("startedAt", now());
                phase.put("toolCallCount", numberInt(phase.get("toolCallCount"), 0) + 1);
                saveLocked(runtime);
            }
            Map<String, Object> result = executeTool(runtime, reviewPhase, entry);
            synchronized (runtime.lock) {
                entry.putAll(result);
                entry.put("finishedAt", now());
                if (!entry.containsKey("observation") || entry.get("observation") == null) {
                    entry.put("observation", observation(entry));
                }
                appendToolMessageIfAbsent(list(phase, "messages"), entry);
                saveLocked(runtime);
            }
        }
    }

    private Map<String, Object> executeTool(RunRuntime runtime, boolean reviewPhase, Map<String, Object> entry) {
        Map<String, Object> result = new LinkedHashMap<>();
        String functionName = text(entry.get("functionName"));
        String actual = text(entry.get("toolName"));
        result.put("functionName", functionName);
        result.put("toolName", actual);
        result.put("invoked", false);
        result.put("ok", false);
        result.put("status", "rejected");
        result.put("error", null);
        result.put("output", null);
        result.put("durationMs", 0L);
        if (actual == null) {
            result.put("error", error("TOOL_NOT_FOUND", "模型调用了未知工具别名: " + functionName, false));
            return result;
        }
        List<?> allowedTools;
        ReActLimits limits;
        String sessionId;
        synchronized (runtime.lock) {
            allowedTools = asList(runtime.state.get("allowedTools"));
            limits = limitsOf(runtime.state);
            sessionId = text(runtime.state.get("sessionId"));
        }
        if (!listContains(allowedTools, actual)) {
            result.put("error", error("TOOL_NOT_ALLOWED", "工具不在本次运行允许列表中: " + actual, false));
            return result;
        }
        ToolRegistry.Entry registered = toolRegistry.find(actual);
        if (registered == null) {
            result.put("error", error("TOOL_NOT_FOUND", "工具不存在或已被卸载: " + actual, false));
            return result;
        }
        ToolDescriptor descriptor = registered.provider().descriptor();
        if (reviewPhase && descriptor.kind() != ToolKind.read) {
            result.put("error", error("REVIEW_TOOL_NOT_ALLOWED", "复核阶段只能调用只读工具: " + actual, false));
            return result;
        }
        String argumentsJson = text(entry.get("argumentsJson"));
        LinkedHashMap<String, Object> arguments;
        try {
            if (argumentsJson == null || argumentsJson.isBlank()) {
                arguments = new LinkedHashMap<>();
            } else {
                Object parsed = mapper.readValue(argumentsJson, Object.class);
                if (!(parsed instanceof Map<?, ?>)) {
                    throw new IllegalArgumentException("工具参数必须是 JSON 对象");
                }
                arguments = asStringObjectMap(parsed);
            }
        } catch (Exception exception) {
            result.put("error", error("TOOL_ARGUMENT_INVALID", "工具参数不是合法 JSON 对象: " + messageOf(exception), false));
            return result;
        }
        result.put("arguments", arguments);
        String idempotencyKey = "react:" + runtime.runId + ":" + (reviewPhase ? REVIEW : ACT) + ":r" + entry.get("round")
                + ":" + entry.get("modelToolCallId");
        result.put("idempotencyKey", idempotencyKey);
        long remaining = limits.timeoutMs() - currentElapsedMs(runtime);
        if (remaining <= 0) {
            checkAbort(runtime);
            result.put("error", error("REACT_TOOL_TIMEOUT", "运行活动时间预算已用尽", false));
            return result;
        }
        Long requestedTimeout = Math.min(descriptor.timeoutDefaultMs(), Math.max(1L, remaining));
        result.put("invoked", true);
        result.put("requestedTimeoutMs", requestedTimeout);
        try {
            ExecutionTraceContext trace = new ExecutionTraceContext(sessionId, runtime.runId, null, null, null, null,
                    runtime.runId, null);
            Map<String, Object> record = toolInvocations.invoke(actual, arguments, requestedTimeout, idempotencyKey, trace);
            String status = text(record.get("status"));
            result.put("status", status == null ? "failed" : status);
            result.put("ok", Boolean.TRUE.equals(record.get("ok")));
            result.put("output", record.get("output"));
            result.put("error", record.get("error"));
            result.put("durationMs", record.get("durationMs"));
            result.put("toolCallId", record.get("toolCallId"));
            result.put("executionEventId", record.get("executionEventId"));
            result.put("logRef", record.get("logRef"));
            result.put("truncated", record.get("truncated"));
            result.put("outputBytes", record.get("outputBytes"));
            return result;
        } catch (Exception exception) {
            checkAbort(runtime);
            if (exception instanceof ApiException api) {
                result.put("status", "rejected");
                result.put("error", error(api.code(), api.getMessage(), api.retryable()));
            } else {
                result.put("status", "failed");
                result.put("error", error("TOOL_INVOCATION_FAILED", messageOf(exception), true));
            }
            result.put("durationMs", 0L);
            return result;
        }
    }

    private String observation(Map<String, Object> entry) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tool", entry.get("toolName") == null ? entry.get("functionName") : entry.get("toolName"));
        if (entry.get("functionName") != null) {
            payload.put("requestedName", entry.get("functionName"));
        }
        payload.put("ok", Boolean.TRUE.equals(entry.get("ok")));
        payload.put("status", entry.get("status"));
        if (Boolean.TRUE.equals(entry.get("ok"))) {
            payload.put("output", entry.get("output"));
        } else if (entry.get("error") != null) {
            payload.put("error", entry.get("error"));
        }
        String text;
        try {
            text = mapper.writeValueAsString(payload);
        } catch (Exception exception) {
            text = "{\"ok\":false,\"status\":\"serialization_error\"}";
        }
        if (text.length() > maxObservationChars) {
            return text.substring(0, maxObservationChars) + "\n...[observation truncated]...";
        }
        return text;
    }

    private void appendToolMessageIfAbsent(List<Object> messages, Map<String, Object> entry) {
        String callId = text(entry.get("modelToolCallId"));
        for (Object item : messages) {
            Map<String, Object> message = asMap(item);
            if ("tool".equals(text(message.get("role"))) && callId != null && callId.equals(text(message.get("tool_call_id")))) {
                return;
            }
        }
        Map<String, Object> toolMessage = new LinkedHashMap<>();
        toolMessage.put("role", "tool");
        toolMessage.put("tool_call_id", callId);
        toolMessage.put("name", entry.get("functionName"));
        toolMessage.put("content", text(entry.get("observation")) == null ? observation(entry) : entry.get("observation"));
        messages.add(toolMessage);
    }

    private List<Map<String, Object>> toolSchemas(RunRuntime runtime, boolean reviewPhase) {
        List<Map<String, Object>> result = new ArrayList<>();
        LinkedHashMap<String, String> aliases = asAliasMap(runtime.state.get("toolAliases"));
        List<?> reviewAliases = reviewPhase && runtime.state.get("review") instanceof Map<?, ?> review
                ? asList(review.get("availableTools")) : null;
        Set<String> allowedReview = null;
        if (reviewAliases != null) {
            allowedReview = new HashSet<>();
            for (Object item : reviewAliases) {
                if (item != null) {
                    allowedReview.add(String.valueOf(item));
                }
            }
        }
        for (Map.Entry<String, String> alias : aliases.entrySet()) {
            if (reviewPhase) {
                if (allowedReview != null && !allowedReview.contains(alias.getKey())) {
                    continue;
                }
                ToolRegistry.Entry registered = toolRegistry.find(alias.getValue());
                if (registered == null || registered.provider().descriptor().kind() != ToolKind.read) {
                    continue;
                }
            }
            ToolRegistry.Entry registered = toolRegistry.find(alias.getValue());
            if (registered == null) {
                continue;
            }
            ToolDescriptor descriptor = registered.provider().descriptor();
            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", alias.getKey());
            function.put("description", descriptor.description());
            function.put("parameters", descriptor.inputSchema());
            Map<String, Object> tool = new LinkedHashMap<>();
            tool.put("type", "function");
            tool.put("function", function);
            result.add(tool);
        }
        return result;
    }

    private void checkStop(RunRuntime runtime) {
        synchronized (runtime.lock) {
            String status = text(runtime.state.get("status"));
            if (TERMINAL.contains(status)) {
                throw StopLoop.INSTANCE;
            }
            if (runtime.shutdownRequested) {
                finishLocked(runtime, "interrupted", "PROCESS_SHUTDOWN",
                        error("REACT_PROCESS_SHUTDOWN", "进程正在关闭，运行已中断，可稍后恢复", true));
                throw StopLoop.INSTANCE;
            }
            if (runtime.cancelRequested) {
                finishLocked(runtime, "canceled", "CANCELED",
                        error("REACT_CANCELED", "运行已取消", false));
                throw StopLoop.INSTANCE;
            }
            if (runtime.timeoutRequested) {
                finishLocked(runtime, "timeout", "TIMEOUT",
                        error("REACT_TIMEOUT", "达到活动运行时间上限", false));
                throw StopLoop.INSTANCE;
            }
            if (runtime.pauseRequested) {
                finishPausedLocked(runtime);
                throw StopLoop.INSTANCE;
            }
        }
    }

    private void checkAbort(RunRuntime runtime) {
        synchronized (runtime.lock) {
            String status = text(runtime.state.get("status"));
            if (TERMINAL.contains(status)) {
                throw StopLoop.INSTANCE;
            }
            if (runtime.shutdownRequested) {
                finishLocked(runtime, "interrupted", "PROCESS_SHUTDOWN",
                        error("REACT_PROCESS_SHUTDOWN", "进程正在关闭，运行已中断，可稍后恢复", true));
                throw StopLoop.INSTANCE;
            }
            if (runtime.cancelRequested) {
                finishLocked(runtime, "canceled", "CANCELED",
                        error("REACT_CANCELED", "运行已取消", false));
                throw StopLoop.INSTANCE;
            }
            if (runtime.timeoutRequested) {
                finishLocked(runtime, "timeout", "TIMEOUT",
                        error("REACT_TIMEOUT", "达到活动运行时间上限", false));
                throw StopLoop.INSTANCE;
            }
        }
    }

    private void finishPausedLocked(RunRuntime runtime) {
        Map<String, Object> state = runtime.state;
        runtime.accountedElapsedMs = currentElapsedMs(runtime);
        runtime.segmentStartedAtMs = 0;
        state.put("status", "paused");
        state.put("pausedAt", now());
        state.put("updatedAt", now());
        state.put("elapsedMs", runtime.accountedElapsedMs);
        cancelTimeout(runtime);
        publishEventLocked(runtime, "paused", null);
        saveLocked(runtime);
        log.info("react.run.paused runId={} phase={} rounds={} tools={}", runtime.runId, state.get("phase"),
                numberInt(state.get("roundCount"), 0), numberInt(state.get("toolCallCount"), 0));
    }

    private void finishLocked(RunRuntime runtime, String status, String stopReason, Map<String, Object> error) {
        Map<String, Object> state = runtime.state;
        if (TERMINAL.contains(text(state.get("status")))) {
            return;
        }
        runtime.accountedElapsedMs = currentElapsedMs(runtime);
        runtime.segmentStartedAtMs = 0;
        state.put("status", status);
        state.put("stopReason", stopReason);
        state.put("error", error);
        state.put("updatedAt", now());
        if ("completed".equals(status)) {
            state.put("completedAt", now());
            state.put("endedAt", now());
        } else {
            if ("paused".equals(status) || "interrupted".equals(status)) {
                state.put("pausedAt", state.get("pausedAt") == null ? now() : state.get("pausedAt"));
            } else {
                state.put("endedAt", now());
            }
        }
        state.put("elapsedMs", runtime.accountedElapsedMs);
        state.put("durationMs", runtime.accountedElapsedMs);
        if (!"paused".equals(status)) {
            settleInFlightTools(state);
            settleRunningRounds(state, status);
        }
        if (state.get("review") instanceof Map<?, ?> rawReview) {
            Map<String, Object> review = asMap(rawReview);
            if (("failed".equals(status) || "canceled".equals(status) || "timeout".equals(status) || "limited".equals(status))
                    && "running".equals(text(review.get("status")))) {
                review.put("status", "aborted");
            }
        }
        cancelTimeout(runtime);
        publishEventLocked(runtime, status, stopReason);
        saveLocked(runtime);
        log.info("react.run.{} runId={} phase={} stopReason={} elapsedMs={} rounds={} tools={}",
                status, runtime.runId, state.get("phase"), stopReason, runtime.accountedElapsedMs,
                numberInt(state.get("roundCount"), 0), numberInt(state.get("toolCallCount"), 0));
    }

    /**
     * A terminal/failed run can never silently leave a tool looking "running": if an in-flight non-idempotent call
     * was interrupted before its result was persisted, report it as unknown. It is never retried automatically.
     */
    private void settleInFlightTools(Map<String, Object> state) {
        for (boolean reviewPhase : new boolean[]{false, true}) {
            Map<String, Object> phase = reviewPhase ? asMap(state.get("review")) : state;
            if (phase == null) {
                continue;
            }
            for (Object item : list(phase, "toolCalls")) {
                Map<String, Object> entry = asMap(item);
                if ("running".equals(text(entry.get("status")))) {
                    entry.put("status", "unknown");
                    entry.put("ok", false);
                    entry.put("invoked", true);
                    entry.put("error", error("REACT_TOOL_RESULT_UNKNOWN",
                            "工具调用尚未完成运行已终止；结果未知，未自动重试", false));
                    entry.put("finishedAt", now());
                    if (entry.get("observation") == null) {
                        entry.put("observation", observation(entry));
                    }
                }
            }
        }
    }

    /** A terminal run must not keep a model round in "running"; an incomplete round is an honest failed/canceled round. */
    private void settleRunningRounds(Map<String, Object> state, String runStatus) {
        String roundStatus = switch (runStatus) {
            case "canceled" -> "canceled";
            case "timeout" -> "timeout";
            case "interrupted" -> "interrupted";
            default -> "failed";
        };
        for (boolean reviewPhase : new boolean[]{false, true}) {
            Map<String, Object> phase = reviewPhase ? asMap(state.get("review")) : state;
            if (phase == null) {
                continue;
            }
            for (Object item : list(phase, "rounds")) {
                Map<String, Object> round = asMap(item);
                if ("running".equals(text(round.get("status")))) {
                    if (round.get("assistant") != null) {
                        round.put("status", "completed");
                    } else {
                        round.put("status", roundStatus);
                        round.put("endedAt", now());
                        if (round.get("error") == null) {
                            round.put("error", error("REACT_ROUND_INTERRUPTED",
                                    "模型轮次在终态前未完成: " + runStatus, false));
                        }
                    }
                }
            }
        }
    }

    private void saveLocked(RunRuntime runtime) {
        runtime.state.put("updatedAt", now());
        runtime.state.put("elapsedMs", currentElapsedMs(runtime));
        saveRaw(runtime.state);
    }

    private void saveRaw(Map<String, Object> state) {
        try {
            store.save(state);
        } catch (Exception exception) {
            throw new IllegalStateException("保存 ReAct 运行失败: " + exception.getMessage(), exception);
        }
    }

    private void publishEventLocked(RunRuntime runtime, String suffix, String stopReason) {
        try {
            int seq = numberInt(runtime.state.get("eventSeq"), 0) + 1;
            runtime.state.put("eventSeq", seq);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("status", runtime.state.get("status"));
            payload.put("phase", runtime.state.get("phase"));
            payload.put("stopReason", stopReason);
            payload.put("roundCount", numberInt(runtime.state.get("roundCount"), 0));
            payload.put("toolCallCount", numberInt(runtime.state.get("toolCallCount"), 0));
            if (runtime.state.get("review") instanceof Map<?, ?> review) {
                payload.put("reviewStatus", review.get("status"));
                payload.put("reviewVerdict", review.get("verdict"));
            }
            executionEvents.publish(new ExecutionEventDraft(
                    ExecutionEventDraft.id("react", runtime.runId, "e" + seq),
                    "react.run." + suffix, System.currentTimeMillis(), "core.react", "AetherEvolve",
                    text(runtime.state.get("sessionId")), runtime.runId, null, null, null, null, null, null,
                    runtime.runId, null, text(runtime.state.get("status")), payload, null));
        } catch (Exception exception) {
            log.warn("react.run.event_failed runId={} reason={}", runtime.runId, exception.toString());
        }
    }

    private long currentElapsedMs(RunRuntime runtime) {
        return runtime.accountedElapsedMs + (runtime.segmentStartedAtMs > 0 ? Math.max(0, System.currentTimeMillis() - runtime.segmentStartedAtMs) : 0);
    }

    private void cancelTimeout(RunRuntime runtime) {
        ScheduledFuture<?> future = runtime.timeoutFuture;
        if (future != null) {
            future.cancel(false);
            runtime.timeoutFuture = null;
        }
    }

    private void timeoutRuntime(RunRuntime runtime) {
        boolean emptyWorker = false;
        synchronized (runtime.lock) {
            if (TERMINAL.contains(text(runtime.state.get("status"))) || "paused".equals(text(runtime.state.get("status")))
                    || "interrupted".equals(text(runtime.state.get("status")))) {
                return;
            }
            if (runtime.worker == null) {
                emptyWorker = true;
            } else {
                runtime.timeoutRequested = true;
            }
        }
        if (emptyWorker) {
            synchronized (runtime.lock) {
                if (!TERMINAL.contains(text(runtime.state.get("status")))) {
                    finishLocked(runtime, "timeout", "TIMEOUT", error("REACT_TIMEOUT", "达到活动运行时间上限", false));
                }
            }
            return;
        }
        runtime.token.cancel();
        Thread worker = runtime.worker;
        if (worker != null) {
            worker.interrupt();
        }
    }

    public Map<String, Object> view(String runId) {
        RunRuntime runtime = runtimes.get(runId);
        Map<String, Object> copy;
        long elapsed;
        if (runtime != null) {
            synchronized (runtime.lock) {
                copy = asMap(mapper.convertValue(runtime.state, LinkedHashMap.class));
                elapsed = currentElapsedMs(runtime);
            }
        } else {
            Map<String, Object> stored = store.load(runId);
            if (stored == null) {
                throw notFound(runId);
            }
            copy = asMap(mapper.convertValue(stored, LinkedHashMap.class));
            elapsed = numberLong(copy.get("elapsedMs"), 0L);
        }
        copy.put("elapsedMs", elapsed);
        copy.put("durationMs", elapsed);
        copy.put("terminal", TERMINAL.contains(text(copy.get("status"))));
        copy.put("resumable", RESUMABLE.contains(text(copy.get("status"))));
        return copy;
    }

    public Map<String, Object> listRuns(int limit) {
        int bounded = Math.max(1, Math.min(limit, 200));
        List<Map<String, Object>> runs = store.listAll();
        List<Map<String, Object>> summaries = new ArrayList<>();
        Map<String, Object> counts = new LinkedHashMap<>();
        for (Map<String, Object> run : runs) {
            String status = text(run.get("status"));
            counts.put(status, numberInt(counts.get(status), 0) + 1);
        }
        for (Map<String, Object> run : runs) {
            if (summaries.size() >= bounded) {
                break;
            }
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("runId", run.get("runId"));
            summary.put("goal", run.get("goal"));
            summary.put("status", run.get("status"));
            summary.put("phase", run.get("phase"));
            summary.put("providerId", run.get("providerId"));
            summary.put("model", run.get("model"));
            summary.put("createdAt", run.get("createdAt"));
            summary.put("startedAt", run.get("startedAt"));
            summary.put("updatedAt", run.get("updatedAt"));
            summary.put("endedAt", run.get("endedAt"));
            summary.put("elapsedMs", run.get("elapsedMs"));
            summary.put("roundCount", run.get("roundCount"));
            summary.put("toolCallCount", run.get("toolCallCount"));
            summary.put("stopReason", run.get("stopReason"));
            summary.put("finalAnswer", run.get("finalAnswer"));
            Map<String, Object> review = asMap(run.get("review"));
            if (review != null) {
                summary.put("reviewStatus", review.get("status"));
                summary.put("reviewVerdict", review.get("verdict"));
            }
            summary.put("resumable", RESUMABLE.contains(text(run.get("status"))));
            summary.put("usage", aggregateUsageOfRun(run));
            summaries.add(summary);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("total", runs.size());
        response.put("returned", summaries.size());
        response.put("limit", bounded);
        response.put("counts", counts);
        response.put("runs", summaries);
        return response;
    }

    public Map<String, Object> pauseRun(String runId) {
        RunRuntime runtime = runtimes.get(runId);
        if (runtime == null) {
            Map<String, Object> stored = store.load(runId);
            if (stored == null) {
                throw notFound(runId);
            }
            String status = text(stored.get("status"));
            if ("paused".equals(status) || "pausing".equals(status)) {
                return view(runId);
            }
            if (TERMINAL.contains(status)) {
                throw conflict("REACT_RUN_TERMINAL", "运行已终止: " + status);
            }
            throw conflict("REACT_RUN_NOT_RUNNING", "运行当前不在活动状态，无法暂停: " + status);
        }
        synchronized (runtime.lock) {
            String status = text(runtime.state.get("status"));
            if (TERMINAL.contains(status)) {
                throw conflict("REACT_RUN_TERMINAL", "运行已终止: " + status);
            }
            if ("pausing".equals(status) || "paused".equals(status)) {
                return view(runId);
            }
            if (!"running".equals(status)) {
                throw conflict("REACT_RUN_NOT_RUNNING", "运行当前不在活动状态，无法暂停: " + status);
            }
            runtime.pauseRequested = true;
            runtime.state.put("status", "pausing");
            saveLocked(runtime);
            log.info("react.run.pause_requested runId={} phase={}", runtime.runId, runtime.state.get("phase"));
        }
        return view(runId);
    }

    public Map<String, Object> resumeRun(String runId) {
        RunRuntime existing = runtimes.get(runId);
        if (existing != null) {
            throw conflict("REACT_RUN_ALREADY_ACTIVE", "运行正在执行，不能恢复: " + text(existing.state.get("status")));
        }
        Map<String, Object> stored = store.load(runId);
        if (stored == null) {
            throw notFound(runId);
        }
        String status = text(stored.get("status"));
        if (!RESUMABLE.contains(status)) {
            throw conflict("REACT_RUN_NOT_RESUMABLE", "只有 paused/interrupted 运行可以恢复，当前: " + status);
        }
        normalizeAfterInterruption(stored);
        RunRuntime runtime = new RunRuntime(runId, stored);
        if (runtimes.putIfAbsent(runId, runtime) != null) {
            throw conflict("REACT_RUN_ALREADY_ACTIVE", "运行已在执行");
        }
        try {
            startRuntime(runtime, true);
        } catch (RuntimeException exception) {
            runtimes.remove(runId, runtime);
            throw exception;
        }
        return view(runId);
    }

    public Map<String, Object> cancelRun(String runId) {
        RunRuntime runtime = runtimes.get(runId);
        if (runtime == null) {
            Map<String, Object> stored = store.load(runId);
            if (stored == null) {
                throw notFound(runId);
            }
            String status = text(stored.get("status"));
            if (!TERMINAL.contains(status)) {
                Map<String, Object> cancellationError = error("REACT_CANCELED", "运行已取消", false);
                stored.put("status", "canceled");
                stored.put("stopReason", "CANCELED");
                stored.put("error", cancellationError);
                stored.put("endedAt", now());
                stored.put("updatedAt", now());
                if (stored.get("review") instanceof Map<?, ?> rawReview) {
                    Map<String, Object> review = asMap(rawReview);
                    if ("running".equals(text(review.get("status")))) {
                        review.put("status", "aborted");
                    }
                }
                saveRaw(stored);
                log.info("react.run.canceled_stored runId={} previousStatus={}", runId, status);
            }
            return view(runId);
        }
        boolean shouldInterrupt = false;
        synchronized (runtime.lock) {
            String status = text(runtime.state.get("status"));
            if (!TERMINAL.contains(status)) {
                runtime.cancelRequested = true;
                runtime.state.put("status", "canceling");
                saveLocked(runtime);
                shouldInterrupt = runtime.worker != null;
                if (!shouldInterrupt) {
                    finishLocked(runtime, "canceled", "CANCELED", error("REACT_CANCELED", "运行已取消", false));
                }
            }
        }
        if (shouldInterrupt) {
            runtime.token.cancel();
            Thread worker = runtime.worker;
            if (worker != null) {
                worker.interrupt();
            }
        }
        return view(runId);
    }

    @PreDestroy
    void shutdown() {
        shuttingDown = true;
        for (RunRuntime runtime : runtimes.values()) {
            synchronized (runtime.lock) {
                runtime.shutdownRequested = true;
                cancelTimeout(runtime);
            }
            runtime.token.cancel();
            Thread worker = runtime.worker;
            if (worker != null) {
                worker.interrupt();
            }
        }
        watchdog.shutdownNow();
    }

    private ReActLimits limitsOf(Map<String, Object> state) {
        Object raw = state.get("limits");
        if (raw instanceof Map<?, ?> map) {
            return ReActLimits.from(asStringObjectMap(map));
        }
        return ReActLimits.defaults();
    }

    private Map<String, Object> phaseState(Map<String, Object> state, boolean reviewPhase) {
        return reviewPhase ? asMap(state.get("review")) : state;
    }

    private Map<String, Object> message(String role, String content) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", role);
        message.put("content", content);
        return message;
    }

    private static Map<String, Object> error(String code, String message, boolean retryable) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        error.put("retryable", retryable);
        return error;
    }

    private static String messageOf(Throwable throwable) {
        if (throwable == null) {
            return "unknown";
        }
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "REACT_REQUEST_INVALID", message);
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    private static ApiException notFound(String runId) {
        return new ApiException(HttpStatus.NOT_FOUND, "REACT_RUN_NOT_FOUND", "ReAct 运行不存在: " + runId);
    }

    private static String now() {
        return Instant.now().toString();
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String string = String.valueOf(value).trim();
        return string.isEmpty() ? null : string;
    }

    private static int numberInt(Object value, int defaultValue) {
        return value instanceof Number number ? number.intValue() : defaultValue;
    }

    /**
     * Aggregate only usage actually reported by model rounds. A null usage is
     * counted as unknown instead of being silently treated as zero tokens.
     */
    private static Map<String, Object> aggregateUsageOfRun(Map<String, Object> run) {
        List<Map<String, Object>> rounds = new ArrayList<>();
        Object actRounds = run.get("rounds");
        if (actRounds instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> round = asMap(item);
                if (round != null) {
                    rounds.add(round);
                }
            }
        }
        Map<String, Object> review = asMap(run.get("review"));
        if (review != null) {
            Object reviewRounds = review.get("rounds");
            if (reviewRounds instanceof List<?> list) {
                for (Object item : list) {
                    Map<String, Object> round = asMap(item);
                    if (round != null) {
                        rounds.add(round);
                    }
                }
            }
        }
        int known = 0;
        long prompt = 0;
        long completion = 0;
        long total = 0;
        long cached = 0;
        long reasoning = 0;
        for (Map<String, Object> round : rounds) {
            Map<String, Object> usage = asMap(round.get("usage"));
            if (usage == null) {
                continue;
            }
            known++;
            prompt += numberLong(usage.get("promptTokens"), 0L);
            completion += numberLong(usage.get("completionTokens"), 0L);
            total += numberLong(usage.get("totalTokens"), 0L);
            cached += numberLong(usage.get("cachedPromptTokens"), 0L);
            reasoning += numberLong(usage.get("reasoningTokens"), 0L);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("calls", rounds.size());
        summary.put("knownUsageCalls", known);
        summary.put("unknownUsageCalls", rounds.size() - known);
        summary.put("promptTokens", known == 0 ? null : prompt);
        summary.put("completionTokens", known == 0 ? null : completion);
        summary.put("totalTokens", known == 0 ? null : total);
        summary.put("cachedPromptTokens", known == 0 ? null : cached);
        summary.put("reasoningTokens", known == 0 ? null : reasoning);
        return summary;
    }

    private static long numberLong(Object value, long defaultValue) {
        return value instanceof Number number ? number.longValue() : defaultValue;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            boolean stringKeys = true;
            for (Object key : map.keySet()) {
                if (!(key instanceof String)) {
                    stringKeys = false;
                    break;
                }
            }
            if (stringKeys) {
                // Return the underlying mutable map: round/tool/review updates rely on mutating persisted state.
                return (Map<String, Object>) map;
            }
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return result;
        }
        return null;
    }

    private static LinkedHashMap<String, Object> asStringObjectMap(Object raw) {
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return result;
    }

    private static LinkedHashMap<String, String> asAliasMap(Object raw) {
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getValue() != null) {
                    result.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
                }
            }
        }
        return result;
    }

    private static List<Object> list(Map<String, Object> parent, String key) {
        if (parent == null) {
            return new ArrayList<>();
        }
        Object raw = parent.get(key);
        if (raw instanceof List<?> list) {
            @SuppressWarnings("unchecked")
            List<Object> result = (List<Object>) raw;
            return result;
        }
        List<Object> created = new ArrayList<>();
        parent.put(key, created);
        return created;
    }

    private static List<?> asList(Object raw) {
        return raw instanceof List<?> list ? list : List.of();
    }

    private static boolean listContains(Object raw, String value) {
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && String.valueOf(item).equals(value)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean anyInvoked(List<Object> entries) {
        for (Object item : entries) {
            if (Boolean.TRUE.equals(asMap(item).get("invoked"))) {
                return true;
            }
        }
        return false;
    }
}
