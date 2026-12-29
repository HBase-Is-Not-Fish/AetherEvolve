package com.zhiyong.HuJing.AetherEvolve.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.plugin.CancellationTokenImpl;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelStreamListener;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@RestController
@RequestMapping("/api/v1")
public class ModelController {
    private final ModelCatalogService catalog;
    private final ModelService models;
    private final ModelCallStore calls;

    public ModelController(ModelCatalogService catalog, ModelService models, ModelCallStore calls) {
        this.catalog = catalog;
        this.models = models;
        this.calls = calls;
    }

    @GetMapping("/models")
    public Map<String, Object> overview() {
        return models.overview();
    }

    @PostMapping("/models/providers")
    public Map<String, Object> upsert(@RequestBody Map<String, Object> body) {
        ModelSource source = catalog.upsert(body);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("source", catalog.sourceView(source));
        return response;
    }

    @PutMapping("/models/providers/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody Map<String, Object> body) {
        Map<String, Object> copy = new LinkedHashMap<>(body == null ? Map.of() : body);
        copy.put("id", id);
        return upsert(copy);
    }

    @DeleteMapping("/models/providers/{id}")
    public Map<String, Object> remove(@PathVariable String id) {
        catalog.remove(id);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("deleted", id);
        return response;
    }

    @PostMapping("/models/providers/{id}/discover")
    public Map<String, Object> discover(@PathVariable String id, @RequestParam(value = "refresh", required = false, defaultValue = "false") boolean refresh) {
        return catalog.discover(id, refresh);
    }

    @PutMapping("/models/providers/{id}/model-preferences")
    public Map<String, Object> updateModelPreference(@PathVariable String id, @RequestBody Map<String, Object> body) {
        return catalog.updateModelPreference(id, body);
    }

    @PostMapping("/models/chat")
    public Object chat(@RequestBody Map<String, Object> body, @RequestParam(value = "provider", required = false) String provider,
                       @RequestHeader(value = "X-Aether-Task-Id", required = false) String taskId,
                       @RequestHeader(value = "X-Aether-Session-Id", required = false) String sessionId,
                       @RequestHeader(value = "X-Aether-Feature", required = false) String feature,
                       @RequestHeader(value = "X-Aether-Caller", required = false) String caller) {
        if (body == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_INVALID", "request不能为空");
        }
        ModelAttribution attribution = new ModelAttribution(taskId, sessionId, feature, caller);
        Object streamValue = body.get("stream");
        boolean stream = Boolean.TRUE.equals(streamValue) || "true".equalsIgnoreCase(String.valueOf(streamValue));
        if (!stream) {
            ModelService.ChatExecution execution = models.chat(body, provider, null, null, null, attribution);
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("ok", true);
            response.put("callId", execution.callId());
            response.put("durationMs", execution.durationMs());
            response.put("response", execution.response());
            response.put("usage", execution.response().usage());
            response.put("routing", execution.routing());
            return response;
        }
        SseEmitter emitter = new SseEmitter(0L);
        String callId = ModelService.newCallId();
        CancellationTokenImpl token = new CancellationTokenImpl();
        models.registerCall(callId, token);
        emitter.onError(error -> token.cancel());
        emitter.onTimeout(token::cancel);
        Thread.ofVirtual().name("aether-model-stream-", 0).start(() -> {
            try {
                send(emitter, "start", Map.of("callId", callId, "provider", provider == null ? "" : provider, "stream", true));
                ModelStreamListener listener = new ModelStreamListener() {
                    @Override
                    public void onTextDelta(String delta) {
                        send(emitter, "text_delta", Map.of("delta", delta));
                    }

                    @Override
                    public void onReasoningDelta(String delta) {
                        send(emitter, "reasoning_delta", Map.of("delta", delta));
                    }

                    @Override
                    public void onToolCallDelta(int index, String id, String name, String argumentsDelta) {
                        Map<String, Object> event = new LinkedHashMap<>();
                        event.put("index", index);
                        if (id != null) event.put("id", id);
                        if (name != null) event.put("name", name);
                        if (argumentsDelta != null) event.put("argumentsDelta", argumentsDelta);
                        send(emitter, "tool_call_delta", event);
                    }
                };
                ModelService.ChatExecution execution = models.chat(body, provider, listener, token, callId, attribution);
                Map<String, Object> finalEvent = new LinkedHashMap<>();
                finalEvent.put("callId", callId);
                finalEvent.put("durationMs", execution.durationMs());
                finalEvent.put("response", execution.response());
                finalEvent.put("usage", execution.response().usage());
                finalEvent.put("routing", execution.routing());
                send(emitter, "response", finalEvent);
                send(emitter, "done", Map.of("callId", callId));
                emitter.complete();
            } catch (ApiException exception) {
                Map<String, Object> error = new LinkedHashMap<>();
                error.put("code", exception.code());
                error.put("message", exception.getMessage());
                error.put("retryable", exception.retryable());
                if (exception.details() != null) error.put("details", exception.details());
                try {
                    send(emitter, "error", error);
                } catch (RuntimeException ignored) {
                }
                emitter.complete();
            } catch (Throwable throwable) {
                try {
                    send(emitter, "error", Map.of("code", "MODEL_STREAM_FAILED", "message", String.valueOf(throwable.getMessage())));
                } catch (RuntimeException ignored) {
                }
                emitter.complete();
            }
        });
        return emitter;
    }

    private void send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @GetMapping("/model-calls")
    public Map<String, Object> recent(@RequestParam(value = "limit", required = false, defaultValue = "20") int limit) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("calls", calls.recent(limit));
        return response;
    }

    @GetMapping("/model-calls/{callId}")
    public Map<String, Object> getCall(@PathVariable String callId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("call", calls.get(callId));
        return result;
    }

    @PostMapping("/model-calls/{callId}/cancel")
    public Map<String, Object> cancel(@PathVariable String callId) {
        boolean canceled = models.cancelCall(callId);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("callId", callId);
        response.put("canceled", canceled);
        return response;
    }
}
