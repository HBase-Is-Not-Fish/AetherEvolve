package com.zhiyong.HuJing.AetherEvolve.model;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.http.HttpStatus;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.CancellationToken;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelChoice;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProviderDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRequest;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelResponse;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelStreamListener;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelToolCall;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelUsage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Full OpenAI Chat Completions compatible connector: non-stream, SSE streaming, tool schemas/calls, usage, errors, timeout/cancel.
 * Unknown request options are forwarded untouched; no artificial whitelist.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public final class OpenAiCompatibleProvider implements ModelProvider {
    private final ObjectMapper mapper;
    private final ModelProviderDescriptor descriptor;
    private final String baseUrl;
    private final String apiKey;
    private final long timeoutMs;
    private final HttpClient client;

    public OpenAiCompatibleProvider(ObjectMapper mapper, String providerId, String displayName, String baseUrl, String apiKey, long timeoutMs) {
        this.mapper = mapper;
        this.descriptor = new ModelProviderDescriptor(providerId, displayName, "openai-completions", "OpenAI-compatible HTTP connector (chat/stream/tools/usage)");
        this.baseUrl = stripTrailingSlash(baseUrl);
        this.apiKey = apiKey == null ? "" : apiKey;
        this.timeoutMs = timeoutMs;
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(Math.min(timeoutMs, 15000))).followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    public String baseUrl() {
        return baseUrl;
    }

    @Override
    public ModelProviderDescriptor descriptor() {
        return descriptor;
    }

    public List<ModelCapability> listModels() {
        HttpRequest request = newRequest("/models").GET().build();
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.REQUEST_TIMEOUT, "MODEL_DISCOVERY_FAILED", "模型列表请求被中断", true);
        } catch (HttpTimeoutException exception) {
            throw new ApiException(HttpStatus.GATEWAY_TIMEOUT, "MODEL_DISCOVERY_TIMEOUT", "读取模型列表超时: " + exception.getMessage(), true);
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "MODEL_DISCOVERY_FAILED", "无法连接模型源: " + exception.getMessage(), true);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw upstreamError(response.statusCode(), response.body());
        }
        try {
            JsonNode root = mapper.readTree(response.body());
            JsonNode data = root.path("data");
            if (!data.isArray()) {
                throw new IllegalStateException("missing data[]");
            }
            List<ModelCapability> result = new ArrayList<>();
            for (JsonNode item : data) {
                String id = item.path("id").asText("");
                if (id.isBlank()) {
                    continue;
                }
                Long context = jsonLong(item.path("context_length"));
                if (context == null) {
                    context = jsonLong(item.path("context_window"));
                }
                if (context == null) {
                    context = jsonLong(item.path("max_context_length"));
                }
                if (context == null) {
                    context = jsonLong(item.path("max_model_len"));
                }
                if (context == null) {
                    context = jsonLong(item.path("meta").path("n_ctx"));
                }
                if (context == null) {
                    context = jsonLong(item.path("top_provider").path("context_length"));
                }
                List<String> modalities = new ArrayList<>();
                for (JsonNode modality : item.path("architecture").path("input_modalities")) {
                    if (modality.isString()) {
                        if (!modalities.contains(modality.asText())) modalities.add(modality.asText());
                    }
                }
                if (modalities.isEmpty()) {
                    for (JsonNode modality : item.path("input_modalities")) {
                        if (modality.isString() && !modalities.contains(modality.asText())) {
                            modalities.add(modality.asText());
                        }
                    }
                }
                if (modalities.isEmpty()) {
                    String modality = textOrNull(item.path("architecture").path("modality"));
                    if (modality != null) {
                        String input = modality.contains("->") ? modality.substring(0, modality.indexOf("->")) : modality;
                        for (String part : input.split("\\+")) {
                            String itemPart = part.trim();
                            if (!itemPart.isBlank() && !modalities.contains(itemPart)) modalities.add(itemPart);
                        }
                    }
                }
                if (modalities.isEmpty()) {
                    boolean vision = item.path("capabilities").path("vision").asBoolean(false)
                            || item.path("vision").asBoolean(false)
                            || item.path("architecture").path("vision").asBoolean(false);
                    if (vision) {
                        modalities.add("image");
                    }
                }
                List<String> efforts = new ArrayList<>();
                for (JsonNode effort : item.path("reasoning").path("supported_efforts")) {
                    if (effort.isString()) {
                        efforts.add(effort.asText());
                    }
                }
                String defaultEffort = textOrNull(item.path("reasoning").path("default_effort"));
                String status = textOrNull(item.path("status").path("value"));
                Map<String, Object> metadata = new LinkedHashMap<>();
                for (String key : List.of("object", "created", "owned_by", "source", "asleep", "kv", "basalt")) {
                    if (item.has(key) && !item.get(key).isNull()) {
                        metadata.put(key, mapper.convertValue(item.get(key), Object.class));
                    }
                }
                result.add(new ModelCapability(id, item.path("owned_by").asText(""), context, modalities, efforts, defaultEffort, status, metadata));
            }
            return result;
        } catch (ApiException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "MODEL_INVALID_RESPONSE", "模型列表响应无法解析: " + exception.getMessage(), true);
        }
    }

    @Override
    public ModelResponse invoke(ModelRequest request, ModelStreamListener listener, CancellationToken cancellation) {
        if (cancellation != null) {
            cancellation.throwIfCancelled();
        }
        Map<String, Object> body = new LinkedHashMap<>(request.options());
        body.put("model", request.model());
        body.put("messages", request.messages());
        if (request.tools() != null) {
            body.put("tools", request.tools());
        }
        if (request.toolChoice() != null) {
            body.put("tool_choice", request.toolChoice());
        }
        body.put("stream", request.stream());
        if (request.stream()) {
            body.putIfAbsent("stream_options", Map.of("include_usage", true));
        }
        HttpRequest httpRequest;
        try {
            httpRequest = newRequest("/chat/completions")
                    .header("Content-Type", "application/json")
                    .header("Accept", request.stream() ? "text/event-stream, application/json" : "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_INVALID", "无法序列化模型请求: " + exception.getMessage());
        }
        Thread callingThread = Thread.currentThread();
        if (cancellation != null) {
            cancellation.onCancel(() -> {
                if (!callingThread.isInterrupted()) {
                    callingThread.interrupt();
                }
            });
        }
        ModelStreamListener safeListener = listener == null ? ModelStreamListener.NOOP : listener;
        try {
            if (request.stream()) {
                HttpResponse<InputStream> response = client.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
                try (InputStream input = response.body()) {
                    if (response.statusCode() < 200 || response.statusCode() >= 300) {
                        String errorBody = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                        throw upstreamError(response.statusCode(), errorBody);
                    }
                    String contentType = response.headers().firstValue("Content-Type").orElse("");
                    if (contentType.toLowerCase().contains("text/event-stream")) {
                        return readEventStream(input, request, safeListener, cancellation);
                    }
                    String raw = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                    ModelResponse parsed = parseResponse(mapper.readTree(raw), request.model());
                    emitSyntheticDeltas(parsed, safeListener);
                    return parsed;
                }
            }
            HttpResponse<String> response = client.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw upstreamError(response.statusCode(), response.body());
            }
            return parseResponse(mapper.readTree(response.body()), request.model());
        } catch (ApiException exception) {
            if (cancellation != null && cancellation.isCancellationRequested()) {
                throw new ApiException(HttpStatus.REQUEST_TIMEOUT, "MODEL_CANCELED", "模型请求已取消", false);
            }
            throw exception;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.REQUEST_TIMEOUT, cancellation != null && cancellation.isCancellationRequested() ? "MODEL_CANCELED" : "MODEL_TIMEOUT",
                    cancellation != null && cancellation.isCancellationRequested() ? "模型请求已取消" : "模型请求被中断/超时", cancellation == null || !cancellation.isCancellationRequested());
        } catch (java.util.concurrent.CancellationException exception) {
            throw new ApiException(HttpStatus.REQUEST_TIMEOUT, "MODEL_CANCELED", "模型请求已取消", false);
        } catch (HttpTimeoutException exception) {
            throw new ApiException(HttpStatus.GATEWAY_TIMEOUT, "MODEL_TIMEOUT", "模型请求超时（" + timeoutMs + "ms）: " + exception.getMessage(), true);
        } catch (java.io.IOException exception) {
            if (cancellation != null && cancellation.isCancellationRequested()) {
                throw new ApiException(HttpStatus.REQUEST_TIMEOUT, "MODEL_CANCELED", "模型请求已取消", false);
            }
            throw new ApiException(HttpStatus.BAD_GATEWAY, "MODEL_CONNECTION_FAILED", "模型连接失败: " + exception.getClass().getSimpleName() + ": " + exception.getMessage(), true);
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "MODEL_INVALID_RESPONSE", "模型响应处理失败: " + exception.getClass().getSimpleName() + ": " + exception.getMessage(), true);
        } finally {
            Thread.interrupted();
        }
    }

    private HttpRequest.Builder newRequest(String path) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofMillis(timeoutMs));
        if (!apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        return builder;
    }

    private ModelResponse readEventStream(InputStream input, ModelRequest request, ModelStreamListener listener, CancellationToken cancellation) throws Exception {
        String responseId = "";
        String responseModel = request.model();
        ModelUsage usage = null;
        Map<Integer, ChoiceAccumulator> choices = new TreeMap<>();
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        String line;
        boolean sawDone = false;
        while ((line = reader.readLine()) != null) {
            if (cancellation != null) {
                cancellation.throwIfCancelled();
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith(":") || !trimmed.startsWith("data:")) {
                continue;
            }
            String data = trimmed.substring(5).trim();
            if ("[DONE]".equals(data)) {
                sawDone = true;
                break;
            }
            JsonNode chunk = mapper.readTree(data);
            String id = textOrNull(chunk.path("id"));
            if (id != null) {
                responseId = id;
            }
            String model = textOrNull(chunk.path("model"));
            if (model != null) {
                responseModel = model;
            }
            ModelUsage chunkUsage = parseUsage(chunk.path("usage"));
            if (chunkUsage != null) {
                usage = chunkUsage;
            }
            for (JsonNode choice : chunk.path("choices")) {
                int index = choice.path("index").asInt(0);
                ChoiceAccumulator accumulator = choices.computeIfAbsent(index, ignored -> new ChoiceAccumulator());
                JsonNode delta = choice.path("delta");
                String role = textOrNull(delta.path("role"));
                if (role != null) {
                    accumulator.role = role;
                }
                String content = textOrNull(delta.path("content"));
                if (content != null && !content.isEmpty()) {
                    accumulator.content.append(content);
                    listener.onTextDelta(content);
                }
                String reasoning = textOrNull(delta.path("reasoning_content"));
                if (reasoning == null) {
                    reasoning = textOrNull(delta.path("reasoning"));
                }
                if (reasoning != null && !reasoning.isEmpty()) {
                    accumulator.reasoning.append(reasoning);
                    listener.onReasoningDelta(reasoning);
                }
                for (JsonNode toolCall : delta.path("tool_calls")) {
                    int toolIndex = toolCall.path("index").asInt(0);
                    ToolAccumulator tool = accumulator.tools.computeIfAbsent(toolIndex, ignored -> new ToolAccumulator());
                    String toolId = textOrNull(toolCall.path("id"));
                    String functionName = textOrNull(toolCall.path("function").path("name"));
                    String argumentsDelta = textOrNull(toolCall.path("function").path("arguments"));
                    if (toolId != null) {
                        tool.id = toolId;
                    }
                    if (functionName != null) {
                        tool.name.append(functionName);
                    }
                    if (argumentsDelta != null) {
                        tool.arguments.append(argumentsDelta);
                    }
                    listener.onToolCallDelta(toolIndex, toolId, functionName, argumentsDelta);
                }
                String finish = textOrNull(choice.path("finish_reason"));
                if (finish != null) {
                    accumulator.finishReason = finish;
                }
            }
        }
        List<ModelChoice> resultChoices = new ArrayList<>();
        for (Map.Entry<Integer, ChoiceAccumulator> entry : choices.entrySet()) {
            resultChoices.add(entry.getValue().build(entry.getKey()));
        }
        if (resultChoices.isEmpty() && !sawDone) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "MODEL_INVALID_RESPONSE", "模型流未返回任何 choice", true);
        }
        return new ModelResponse(responseId, responseModel, descriptor.name(), resultChoices, usage);
    }

    private void emitSyntheticDeltas(ModelResponse response, ModelStreamListener listener) {
        for (ModelChoice choice : response.choices()) {
            if (choice.content() != null && !choice.content().isEmpty()) {
                listener.onTextDelta(choice.content());
            }
            if (choice.reasoningContent() != null && !choice.reasoningContent().isEmpty()) {
                listener.onReasoningDelta(choice.reasoningContent());
            }
            int index = 0;
            for (ModelToolCall call : choice.toolCalls()) {
                listener.onToolCallDelta(index++, call.id(), call.name(), call.argumentsJson());
            }
        }
    }

    private ModelResponse parseResponse(JsonNode root, String requestedModel) {
        if (root == null || root.isMissingNode() || !root.isObject()) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "MODEL_INVALID_RESPONSE", "模型返回不是JSON对象", true);
        }
        List<ModelChoice> choices = new ArrayList<>();
        for (JsonNode choice : root.path("choices")) {
            JsonNode message = choice.path("message");
            String content = extractContent(message.path("content"));
            String reasoning = textOrNull(message.path("reasoning_content"));
            if (reasoning == null) {
                reasoning = textOrNull(message.path("reasoning"));
            }
            List<ModelToolCall> toolCalls = new ArrayList<>();
            for (JsonNode call : message.path("tool_calls")) {
                String id = call.path("id").asText("");
                String type = call.path("type").asText("function");
                String name = call.path("function").path("name").asText("");
                JsonNode arguments = call.path("function").path("arguments");
                String argumentsJson;
                if (arguments.isString()) {
                    argumentsJson = arguments.asText("{}");
                } else if (arguments.isMissingNode() || arguments.isNull()) {
                    argumentsJson = "{}";
                } else {
                    argumentsJson = mapper.writeValueAsString(arguments);
                }
                toolCalls.add(new ModelToolCall(id, type, name, argumentsJson));
            }
            choices.add(new ModelChoice(choice.path("index").asInt(choices.size()), message.path("role").asText("assistant"),
                    content, reasoning, textOrNull(choice.path("finish_reason")), toolCalls));
        }
        if (choices.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "MODEL_INVALID_RESPONSE", "模型响应缺少choices", true);
        }
        return new ModelResponse(root.path("id").asText(""), root.path("model").asText(requestedModel), descriptor.name(), choices, parseUsage(root.path("usage")));
    }

    private String extractContent(JsonNode content) {
        if (content == null || content.isMissingNode() || content.isNull()) {
            return null;
        }
        if (content.isString()) {
            return content.asText();
        }
        if (content.isArray()) {
            StringBuilder text = new StringBuilder();
            for (JsonNode part : content) {
                if (part.isString()) {
                    text.append(part.asText());
                } else if (part.path("text").isString()) {
                    text.append(part.path("text").asText());
                }
            }
            return text.toString();
        }
        return mapper.writeValueAsString(content);
    }

    private ModelUsage parseUsage(JsonNode usage) {
        if (usage == null || usage.isMissingNode() || usage.isNull() || !usage.isObject()) {
            return null;
        }
        Long prompt = jsonLong(usage.path("prompt_tokens"));
        Long completion = jsonLong(usage.path("completion_tokens"));
        Long total = jsonLong(usage.path("total_tokens"));
        Long cached = jsonLong(usage.path("prompt_tokens_details").path("cached_tokens"));
        if (cached == null) {
            cached = jsonLong(usage.path("prompt_cache_hit_tokens"));
        }
        Long reasoning = jsonLong(usage.path("completion_tokens_details").path("reasoning_tokens"));
        if (prompt == null && completion == null && total == null) {
            return new ModelUsage(null, null, null, cached, reasoning);
        }
        return new ModelUsage(prompt, completion, total == null && prompt != null && completion != null ? prompt + completion : total, cached, reasoning);
    }

    private ApiException upstreamError(int status, String body) {
        String message = body == null ? "" : body;
        String upstreamCode = null;
        String upstreamType = null;
        String upstreamParam = null;
        try {
            JsonNode parsed = mapper.readTree(body);
            JsonNode error = parsed.path("error");
            if (error.isObject()) {
                message = error.path("message").asText(message);
                upstreamCode = textOrNull(error.path("code"));
                upstreamType = textOrNull(error.path("type"));
                upstreamParam = textOrNull(error.path("param"));
            } else if (parsed.path("message").isString()) {
                message = parsed.path("message").asText();
            }
        } catch (Exception ignored) {
            if (message.length() > 800) {
                message = message.substring(0, 800) + "…";
            }
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("upstreamStatus", status);
        if (upstreamCode != null) details.put("upstreamCode", upstreamCode);
        if (upstreamType != null) details.put("upstreamType", upstreamType);
        if (upstreamParam != null) details.put("upstreamParam", upstreamParam);
        if (status == 400 || status == 404 || status == 409 || status == 422) {
            return new ApiException(status == 404 ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST, "MODEL_BAD_REQUEST", message, false, details);
        }
        if (status == 401 || status == 403) {
            return new ApiException(HttpStatus.BAD_GATEWAY, "MODEL_AUTH_FAILED", message, false, details);
        }
        if (status == 429) {
            return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "MODEL_RATE_LIMITED", message, true, details);
        }
        if (status >= 500) {
            return new ApiException(HttpStatus.BAD_GATEWAY, "MODEL_UPSTREAM_ERROR", message, true, details);
        }
        return new ApiException(HttpStatus.BAD_GATEWAY, "MODEL_UPSTREAM_ERROR", message, false, details);
    }

    private static Long jsonLong(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || !node.isNumber()) {
            return null;
        }
        return node.asLong();
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || !node.isValueNode()) {
            return null;
        }
        String text = node.asText();
        return text == null ? null : text;
    }

    private static String stripTrailingSlash(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static final class ChoiceAccumulator {
        private String role = "assistant";
        private final StringBuilder content = new StringBuilder();
        private final StringBuilder reasoning = new StringBuilder();
        private String finishReason;
        private final Map<Integer, ToolAccumulator> tools = new TreeMap<>();

        private ModelChoice build(int index) {
            List<ModelToolCall> calls = new ArrayList<>();
            for (ToolAccumulator tool : tools.values()) {
                calls.add(new ModelToolCall(tool.id, "function", tool.name.toString(), tool.arguments.toString()));
            }
            return new ModelChoice(index, role, content.length() == 0 ? null : content.toString(),
                    reasoning.length() == 0 ? null : reasoning.toString(), finishReason, calls);
        }
    }

    private static final class ToolAccumulator {
        private String id = "";
        private final StringBuilder name = new StringBuilder();
        private final StringBuilder arguments = new StringBuilder();
    }
}
