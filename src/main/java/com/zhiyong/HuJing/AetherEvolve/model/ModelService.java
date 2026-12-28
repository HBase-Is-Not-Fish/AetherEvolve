package com.zhiyong.HuJing.AetherEvolve.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.execution.ExecutionEventDraft;
import com.zhiyong.HuJing.AetherEvolve.execution.ExecutionEventPublisher;
import com.zhiyong.HuJing.AetherEvolve.ledger.TokenLedgerStore;
import com.zhiyong.HuJing.AetherEvolve.ledger.TokenUsageRecord;
import com.zhiyong.HuJing.AetherEvolve.plugin.CancellationTokenImpl;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.CancellationToken;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRequest;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelResponse;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelStreamListener;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelUsage;
import com.zhiyong.HuJing.AetherEvolve.pricing.PricingOutcome;
import com.zhiyong.HuJing.AetherEvolve.pricing.PricingService;
import tools.jackson.databind.ObjectMapper;

/**
 * Model invocation orchestration: provider selection, OpenAI-compatible request parsing, INFO input/output traces,
 * normalized errors, cancellation and persistent per-call usage records.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Service
public class ModelService {
    private static final Logger log = LoggerFactory.getLogger(ModelService.class);
    private final ModelCatalogService catalog;
    private final ModelProviderRegistry pluginProviders;
    private final ModelCallStore store;
    private final TokenLedgerStore ledger;
    private final PricingService pricing;
    private final ExecutionEventPublisher executionEvents;
    private final ObjectMapper mapper;
    private final Map<String, CancellationTokenImpl> activeCalls = new ConcurrentHashMap<>();

    public ModelService(ModelCatalogService catalog, ModelProviderRegistry pluginProviders, ModelCallStore store,
                        TokenLedgerStore ledger, PricingService pricing, ExecutionEventPublisher executionEvents,
                        ObjectMapper mapper) {
        this.catalog = catalog;
        this.pluginProviders = pluginProviders;
        this.store = store;
        this.ledger = ledger;
        this.pricing = pricing;
        this.executionEvents = executionEvents;
        this.mapper = mapper;
    }

    public record ChatExecution(String callId, ModelResponse response, long durationMs) {
    }

    private record Resolved(ModelProvider provider, String providerId, String providerSource) {
    }

    public static String newCallId() {
        return "mc-" + UUID.randomUUID();
    }

    public void registerCall(String callId, CancellationTokenImpl token) {
        activeCalls.put(callId, token);
    }

    public boolean cancelCall(String callId) {
        CancellationTokenImpl token = activeCalls.get(callId);
        return token != null && token.cancel();
    }

    public Map<String, Object> overview() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        List<Map<String, Object>> sources = new ArrayList<>();
        for (ModelSource source : catalog.sources()) {
            sources.add(catalog.sourceView(source));
        }
        result.put("providers", sources);
        result.put("pluginProviders", pluginProviders.describe());
        result.put("protocols", List.of("openai-completions"));
        result.put("notes", List.of(
                "Model source config is intentionally plaintext for debugging; apiKey is returned/stored as plaintext.",
                "Basalt Local default sample base URL is the founder's LAN address; a localhost fallback is tried during discovery.",
                "Third-party SK sources use type=openai-compatible; vendor-specific protocols can register a ModelProvider via plugin API.",
                "0.0.5.x persists per-call usage to the core SQLite token ledger; analytics are available at /api/v1/observability/tokens.",
                "0.0.5.2 adds the Vben Chat Lite preview for multi-turn operator chat; model sources and model metadata can be managed at /#/models. ReAct/tools/DAG orchestration and context compression are not part of this preview."));
        return result;
    }

    public ChatExecution chat(Map<String, Object> rawBody, String providerHint, ModelStreamListener listener, CancellationToken cancellation, String requestedCallId) {
        return chat(rawBody, providerHint, listener, cancellation, requestedCallId, ModelAttribution.direct());
    }

    public ChatExecution chat(Map<String, Object> rawBody, String providerHint, ModelStreamListener listener, CancellationToken cancellation,
                              String requestedCallId, ModelAttribution attribution) {
        if (rawBody == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_INVALID", "request不能为空");
        }
        ModelAttribution effectiveAttribution = attribution == null ? ModelAttribution.direct() : attribution;
        Map<String, Object> body = new LinkedHashMap<>(rawBody);
        Object providerField = body.remove("provider");
        String explicitProvider = providerHint != null && !providerHint.isBlank() ? providerHint
                : providerField instanceof String text && !text.isBlank() ? text : null;
        Object modelValue = body.remove("model");
        if (!(modelValue instanceof String requestedModel) || requestedModel.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_INVALID", "model不能为空");
        }
        Object messagesValue = body.remove("messages");
        if (!(messagesValue instanceof List<?> rawMessages) || rawMessages.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_INVALID", "messages必须是非空数组");
        }
        List<Map<String, Object>> messages = new ArrayList<>();
        for (Object item : rawMessages) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_INVALID", "messages条目必须是对象");
            }
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) copy.put(String.valueOf(entry.getKey()), entry.getValue());
            messages.add(copy);
        }
        Object toolsValue = body.remove("tools");
        List<Map<String, Object>> tools = null;
        if (toolsValue != null) {
            if (!(toolsValue instanceof List<?> list)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_INVALID", "tools必须是数组");
            }
            tools = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> map)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_INVALID", "tools条目必须是对象");
                }
                Map<String, Object> copy = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) copy.put(String.valueOf(entry.getKey()), entry.getValue());
                tools.add(copy);
            }
        }
        Object toolChoice = body.remove("tool_choice");
        Object streamValue = body.remove("stream");
        boolean stream = Boolean.TRUE.equals(streamValue) || "true".equalsIgnoreCase(String.valueOf(streamValue));
        ModelRequest request = new ModelRequest(requestedModel, messages, tools, toolChoice, stream, body);
        String callId = requestedCallId == null || requestedCallId.isBlank() ? newCallId() : requestedCallId;
        CancellationTokenImpl ownToken = cancellation == null ? new CancellationTokenImpl() : cancellation instanceof CancellationTokenImpl impl ? impl : null;
        CancellationToken effectiveToken = cancellation == null ? ownToken : cancellation;
        if (ownToken != null) activeCalls.put(callId, ownToken);
        Instant started = Instant.now();
        String startedAt = started.toString();
        long occurredAtMs = started.toEpochMilli();
        long start = System.nanoTime();
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("callId", callId);
        record.put("status", "running");
        record.put("providerId", explicitProvider);
        record.put("model", requestedModel);
        record.put("stream", stream);
        record.put("startedAt", startedAt);
        record.put("attribution", effectiveAttribution.toMap());
        Map<String, Object> requestForLog = new LinkedHashMap<>();
        requestForLog.put("model", requestedModel);
        requestForLog.put("messages", sanitize(messages, "messages"));
        if (tools != null) requestForLog.put("tools", tools);
        if (toolChoice != null) requestForLog.put("tool_choice", toolChoice);
        if (!body.isEmpty()) requestForLog.put("options", sanitize(body, "options"));
        record.put("request", requestForLog);
        try {
            store.save(callId, record);
        } catch (Exception exception) {
            log.warn("model.call.record.failed callId={} reason={}", callId, exception.toString());
        }
        Resolved resolved = null;
        ExecutionEventPublisher.Published modelStartEvent = null;
        try {
            resolved = resolve(explicitProvider, requestedModel);
            record.put("providerId", resolved.providerId());
            record.put("providerSource", resolved.providerSource());
            log.info("model.chat.request callId={} provider={} source={} model={} stream={} request={}",
                    callId, resolved.providerId(), resolved.providerSource(), requestedModel, stream, mapper.writeValueAsString(requestForLog));
            modelStartEvent = publishModelEvent("model.call.started", "started", System.currentTimeMillis(), resolved, requestedModel,
                    stream, effectiveAttribution, callId, "running", null, null, null, false);
            if (effectiveToken != null) {
                effectiveToken.throwIfCancelled();
            }
            ModelResponse response = resolved.provider().invoke(request, listener == null ? ModelStreamListener.NOOP : listener, effectiveToken == null ? new CancellationTokenImpl() : effectiveToken);
            long durationMs = Duration.ofNanos(System.nanoTime() - start).toMillis();
            record.put("status", "succeeded");
            record.put("endedAt", Instant.now().toString());
            record.put("durationMs", durationMs);
            record.put("response", response);
            record.put("usage", response.usage());
            PricingOutcome pricingOutcome = safePricing(response.usage(), resolved, requestedModel);
            record.put("pricing", pricingOutcome);
            recordLedger(callId, occurredAtMs, resolved, requestedModel, stream, "succeeded", response.usage(),
                    durationMs, null, effectiveAttribution, pricingOutcome, record);
            publishModelEvent("model.call.completed", "completed", System.currentTimeMillis(), resolved, requestedModel,
                    stream, effectiveAttribution, callId, "succeeded",
                    modelStartEvent != null && !modelStartEvent.failed() ? modelStartEvent.eventId() : null,
                    null, durationMs, Boolean.TRUE.equals(record.get("tokenLedgerRecorded")));
            try {
                store.save(callId, record);
            } catch (Exception exception) {
                log.warn("model.call.record.failed callId={} reason={}", callId, exception.toString());
            }
            log.info("model.chat.response callId={} provider={} model={} status=succeeded durationMs={} response={}",
                    callId, resolved.providerId(), requestedModel, durationMs, mapper.writeValueAsString(response));
            return new ChatExecution(callId, response, durationMs);
        } catch (Exception exception) {
            ApiException normalized = normalize(exception, effectiveToken);
            long durationMs = Duration.ofNanos(System.nanoTime() - start).toMillis();
            record.put("status", "MODEL_CANCELED".equals(normalized.code()) ? "canceled" : "failed");
            record.put("endedAt", Instant.now().toString());
            record.put("durationMs", durationMs);
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", normalized.code());
            error.put("message", normalized.getMessage());
            error.put("retryable", normalized.retryable());
            if (normalized.details() != null) error.put("details", normalized.details());
            record.put("error", error);
            if (resolved != null) {
                PricingOutcome pricingOutcome = safePricing(null, resolved, requestedModel);
                record.put("pricing", pricingOutcome);
                recordLedger(callId, occurredAtMs, resolved, requestedModel, stream, record.get("status").toString(), null,
                        durationMs, normalized.code(), effectiveAttribution, pricingOutcome, record);
                publishModelEvent("model.call.completed", "completed", System.currentTimeMillis(), resolved, requestedModel,
                        stream, effectiveAttribution, callId, record.get("status").toString(),
                        modelStartEvent != null && !modelStartEvent.failed() ? modelStartEvent.eventId() : null,
                        normalized.code(), durationMs, Boolean.TRUE.equals(record.get("tokenLedgerRecorded")));
            }
            try {
                store.save(callId, record);
            } catch (Exception ignored) {
            }
            log.warn("model.chat.response callId={} provider={} model={} status=failed durationMs={} code={} message={}",
                    callId, record.get("providerId"), requestedModel, durationMs, normalized.code(), normalized.getMessage());
            throw normalized;
        } finally {
            if (ownToken != null) activeCalls.remove(callId);
        }
    }

    private PricingOutcome safePricing(ModelUsage usage, Resolved resolved, String model) {
        try {
            return pricing.quote(usage, resolved.providerId(), resolved.providerSource(), model);
        } catch (Exception exception) {
            log.warn("model.pricing.failed provider={} model={} reason={}", resolved.providerId(), model, exception.toString());
            return new PricingOutcome(PricingOutcome.UNPRICED, "none", pricing.currency(), null, null, null, false,
                    "pricing error: " + exception.getClass().getSimpleName());
        }
    }

    private ExecutionEventPublisher.Published publishModelEvent(String type, String phase, long occurredAtMs,
                                                                Resolved resolved, String model, boolean stream,
                                                                ModelAttribution attribution, String callId, String status,
                                                                String causationId, String errorCode, Long durationMs,
                                                                boolean tokenLedgerRecorded) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("providerId", resolved.providerId());
            payload.put("providerSource", resolved.providerSource());
            payload.put("model", model);
            payload.put("feature", attribution.feature());
            payload.put("stream", stream);
            if (durationMs != null) {
                payload.put("durationMs", durationMs);
            }
            if (errorCode != null) {
                payload.put("errorCode", errorCode);
            }
            if ("completed".equals(phase)) {
                payload.put("tokenLedgerRecorded", tokenLedgerRecorded);
            }
            return executionEvents.publish(new ExecutionEventDraft(
                    ExecutionEventDraft.id("model", callId, phase), type, occurredAtMs, "core.model",
                    attribution.caller(), attribution.sessionId(), attribution.taskId(), null, null, null, null,
                    callId, null, attribution.taskId() != null ? attribution.taskId() : callId,
                    causationId, status, payload, null));
        } catch (Exception exception) {
            log.warn("model.execution_event.failed callId={} type={} reason={}", callId, type, exception.toString());
            return new ExecutionEventPublisher.Published(ExecutionEventDraft.id("model", callId, phase), false, false, null, true);
        }
    }

    private void recordLedger(String callId, long occurredAtMs, Resolved resolved, String model, boolean stream, String status,
                              ModelUsage usage, long durationMs, String errorCode, ModelAttribution attribution,
                              PricingOutcome pricingOutcome, Map<String, Object> callRecord) {
        Long prompt = usage == null ? null : usage.promptTokens();
        Long completion = usage == null ? null : usage.completionTokens();
        Long total = usage == null ? null : usage.totalTokens();
        if (total == null && prompt != null && completion != null) {
            total = prompt + completion;
        }
        TokenUsageRecord ledgerRecord = new TokenUsageRecord(
                callId, occurredAtMs, Instant.now().toEpochMilli(), durationMs,
                resolved.providerId(), resolved.providerSource(), model, attribution.feature(), attribution.taskId(),
                attribution.sessionId(), attribution.caller(), stream, status, errorCode,
                prompt, completion, total,
                usage == null ? null : usage.cachedPromptTokens(),
                usage == null ? null : usage.reasoningTokens(),
                pricingOutcome, "live");
        try {
            boolean inserted = ledger.record(ledgerRecord);
            callRecord.put("tokenLedgerRecorded", inserted);
        } catch (Exception exception) {
            callRecord.put("tokenLedgerRecorded", false);
            log.warn("model.token_ledger.failed callId={} reason={}", callId, exception.toString());
        }
    }

    private Resolved resolve(String explicit, String requestedModel) {
        if (explicit != null) {
            ModelSource source = catalog.findSource(explicit);
            if (source != null) {
                if (!source.enabled()) {
                    throw new ApiException(HttpStatus.CONFLICT, "MODEL_SOURCE_DISABLED", "模型源已停用: " + explicit);
                }
                OpenAiCompatibleProvider provider = catalog.providerFor(source);
                return new Resolved(provider, source.id(), "config");
            }
            ModelProvider plugin = pluginProviders.find(explicit);
            if (plugin != null) {
                return new Resolved(plugin, explicit, "plugin");
            }
            throw new ApiException(HttpStatus.NOT_FOUND, "MODEL_PROVIDER_NOT_FOUND", "模型源不存在: " + explicit);
        }
        List<String> failures = new ArrayList<>();
        for (ModelSource source : catalog.sources()) {
            if (!source.enabled()) continue;
            try {
                List<ModelCapability> models = catalog.discoveredModels(source.id());
                if (models.isEmpty()) {
                    catalog.discover(source.id(), false);
                    models = catalog.discoveredModels(source.id());
                }
                if (models.stream().anyMatch(model -> model.id().equals(requestedModel))) {
                    return new Resolved(catalog.providerFor(source), source.id(), "config");
                }
            } catch (Exception exception) {
                failures.add(source.id() + ": " + exception.getMessage());
            }
        }
        throw new ApiException(HttpStatus.NOT_FOUND, "MODEL_NOT_FOUND", "未找到提供模型 " + requestedModel + " 的已配置模型源；可指定provider或先配置/发现源。 " + String.join(" | ", failures));
    }

    private ApiException normalize(Exception exception, CancellationToken token) {
        if (exception instanceof ApiException api) {
            return api;
        }
        if (exception instanceof CancellationException || (token != null && token.isCancellationRequested())) {
            return new ApiException(HttpStatus.REQUEST_TIMEOUT, "MODEL_CANCELED", "模型请求已取消", false);
        }
        if (exception instanceof InterruptedException) {
            Thread.currentThread().interrupt();
            return new ApiException(HttpStatus.GATEWAY_TIMEOUT, "MODEL_TIMEOUT", "模型请求被中断/超时", true);
        }
        return new ApiException(HttpStatus.BAD_GATEWAY, "MODEL_PROVIDER_FAILED", "模型提供方失败: " + exception.getClass().getSimpleName() + ": " + exception.getMessage(), true);
    }

    private Object sanitize(Object value, String key) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), sanitize(entry.getValue(), String.valueOf(entry.getKey())));
            }
            return result;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>();
            for (Object item : list) result.add(sanitize(item, key));
            return result;
        }
        if (value instanceof String text && "url".equals(key) && text.startsWith("data:")) {
            try {
                byte[] bytes = text.substring(text.indexOf(',') + 1).getBytes(StandardCharsets.US_ASCII);
                byte[] decoded = java.util.Base64.getMimeDecoder().decode(bytes);
                String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(decoded));
                return "<data-url omitted sha256=" + digest + " bytes=" + decoded.length + ">";
            } catch (Exception ignored) {
                return "<data-url omitted length=" + text.length() + ">";
            }
        }
        return value;
    }
}
