package com.zhiyong.HuJing.AetherEvolve.model;

import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import jakarta.annotation.PostConstruct;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteCandidate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Plaintext model-source configuration + live /models discovery. Basalt Local is built in with
 * founder's LAN sample address and localhost fallback; any OpenAI-compatible cloud/intranet SK can be added.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Service
public class ModelCatalogService {
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$");
    private static final long DEFAULT_TIMEOUT_MS = 300000;
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;
    private final String basaltBaseUrl;
    private final String basaltFallbackUrl;
    private final String basaltApiKey;
    private final List<ModelSource> builtIns;
    private final Map<String, ModelSource> builtInOverrides = new LinkedHashMap<>();
    private final Map<String, ModelSource> custom = new LinkedHashMap<>();
    private final Map<String, Discovered> discovered = new ConcurrentHashMap<>();
    private final Map<String, String> resolvedBaseUrl = new ConcurrentHashMap<>();
    private final Map<String, Map<String, ModelPreference>> modelPreferences = new ConcurrentHashMap<>();

    private record Discovered(List<ModelCapability> models, String discoveredAt, String baseUrl) {
    }

    private record ModelPreference(Long contextLength, Boolean multimodal, Boolean selected, Integer costStars,
                                   Integer performanceStars) {
    }

    public ModelCatalogService(WorkRoot workRoot, ObjectMapper mapper,
                               @Value("${aether.models.basalt.base-url:http://192.168.88.1:18080/v1}") String basaltBaseUrl,
                               @Value("${aether.models.basalt.fallback-url:http://127.0.0.1:18080/v1}") String basaltFallbackUrl,
                               @Value("${aether.models.basalt.api-key:basalt-local}") String basaltApiKey) {
        this.workRoot = workRoot;
        this.mapper = mapper;
        this.basaltBaseUrl = normalizeBaseUrl(basaltBaseUrl);
        this.basaltFallbackUrl = normalizeBaseUrl(basaltFallbackUrl);
        this.basaltApiKey = basaltApiKey;
        this.builtIns = List.of(new ModelSource("basalt-local", "Basalt Local", "openai-compatible", this.basaltBaseUrl,
                this.basaltApiKey, List.of(this.basaltFallbackUrl), DEFAULT_TIMEOUT_MS, true, true));
    }

    @PostConstruct
    public synchronized void load() {
        Path file = providersFile();
        if (Files.isRegularFile(file)) {
            try {
                JsonNode root = mapper.readTree(Files.readString(file));
                for (JsonNode node : root.path("providers")) {
                    ModelSource source = parseStored(node);
                    if (source != null && !source.builtIn()) {
                        custom.put(source.id(), source);
                    } else if (source != null && builtIns.stream().anyMatch(item -> item.id().equals(source.id()))) {
                        builtInOverrides.put(source.id(), source);
                    }
                }
            } catch (Exception ignored) {
                // A malformed local config must not stop the core; the file is plaintext and can be repaired/deleted.
            }
        }
        loadCatalog();
        loadPreferences();
        migrateLegacySelections();
    }

    private ModelSource parseStored(JsonNode node) {
        String id = node.path("id").asText("");
        if (!ID.matcher(id).matches()) {
            return null;
        }
        List<String> fallback = new ArrayList<>();
        for (JsonNode item : node.path("fallbackBaseUrls")) {
            if (item.isString() && !item.asText().isBlank()) {
                fallback.add(normalizeBaseUrl(item.asText()));
            }
        }
        long timeout = node.path("timeoutMs").asLong(DEFAULT_TIMEOUT_MS);
        return new ModelSource(id, node.path("displayName").asText(id), "openai-compatible",
                normalizeBaseUrl(node.path("baseUrl").asText("")), node.path("apiKey").asText(""),
                fallback, timeout, node.path("builtIn").asBoolean(false), node.path("enabled").asBoolean(true));
    }

    private Path providersFile() {
        return workRoot.path().resolve(".aether/models/providers.json");
    }

    private Path catalogFile() {
        return workRoot.path().resolve(".aether/models/catalog.json");
    }

    private Path preferencesFile() {
        return workRoot.path().resolve(".aether/models/model-preferences.json");
    }

    private synchronized void persist() {
        try {
            Path file = providersFile();
            Files.createDirectories(file.getParent());
            List<Map<String, Object>> items = new ArrayList<>();
            List<ModelSource> storedSources = new ArrayList<>(builtInOverrides.values());
            storedSources.addAll(custom.values());
            for (ModelSource source : storedSources) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", source.id());
                item.put("displayName", source.displayName());
                item.put("type", source.type());
                item.put("baseUrl", source.baseUrl());
                item.put("apiKey", source.apiKey());
                item.put("fallbackBaseUrls", source.fallbackBaseUrls());
                item.put("timeoutMs", source.timeoutMs());
                item.put("builtIn", source.builtIn());
                item.put("enabled", source.enabled());
                items.add(item);
            }
            writeAtomic(file, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("version", 2, "providers", items)).getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "MODEL_CONFIG_SAVE_FAILED", "保存明文模型配置失败: " + exception.getMessage());
        }
    }

    private void writeAtomic(Path file, byte[] bytes) throws Exception {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp-" + ProcessHandle.current().pid());
        Files.write(tmp, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private synchronized void persistCatalog() {
        try {
            List<Map<String, Object>> items = new ArrayList<>();
            for (Map.Entry<String, Discovered> entry : discovered.entrySet()) {
                Discovered cache = entry.getValue();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", entry.getKey());
                item.put("baseUrl", cache.baseUrl());
                item.put("discoveredAt", cache.discoveredAt());
                List<Map<String, Object>> models = new ArrayList<>();
                for (ModelCapability model : cache.models()) {
                    models.add(capabilityMap(model));
                }
                item.put("models", models);
                items.add(item);
            }
            Path file = catalogFile();
            Files.createDirectories(file.getParent());
            writeAtomic(file, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("version", 1, "providers", items)).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            // Discovery cache persistence is an optimization; a failed write must not fail discovery itself.
        }
    }

    private synchronized void persistPreferences() {
        try {
            List<Map<String, Object>> items = new ArrayList<>();
            for (Map.Entry<String, Map<String, ModelPreference>> entry : modelPreferences.entrySet()) {
                List<Map<String, Object>> models = new ArrayList<>();
                for (Map.Entry<String, ModelPreference> model : entry.getValue().entrySet()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", model.getKey());
                    item.put("contextLength", model.getValue().contextLength());
                    item.put("multimodal", model.getValue().multimodal());
                    item.put("selected", model.getValue().selected());
                    item.put("costStars", model.getValue().costStars());
                    item.put("performanceStars", model.getValue().performanceStars());
                    models.add(item);
                }
                if (!models.isEmpty()) {
                    Map<String, Object> provider = new LinkedHashMap<>();
                    provider.put("id", entry.getKey());
                    provider.put("models", models);
                    items.add(provider);
                }
            }
            Path file = preferencesFile();
            Files.createDirectories(file.getParent());
            writeAtomic(file, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("version", 3, "providers", items)).getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "MODEL_CONFIG_SAVE_FAILED", "保存模型能力配置失败: " + exception.getMessage());
        }
    }

    private void loadCatalog() {
        Path file = catalogFile();
        if (!Files.isRegularFile(file)) return;
        try {
            JsonNode root = mapper.readTree(Files.readString(file));
            for (JsonNode item : root.path("providers")) {
                String id = item.path("id").asText("");
                if (id.isBlank()) continue;
                List<ModelCapability> models = new ArrayList<>();
                for (JsonNode node : item.path("models")) {
                    String modelId = node.path("id").asText("");
                    if (modelId.isBlank()) continue;
                    models.add(new ModelCapability(modelId, node.path("ownedBy").asText(""), jsonLong(node.path("contextLength")),
                            textList(node.path("inputModalities")), textList(node.path("reasoningEfforts")),
                            textOrNull(node.path("defaultReasoningEffort")), textOrNull(node.path("status")), Map.of()));
                }
                String baseUrl = item.path("baseUrl").asText("");
                String discoveredAt = textOrNull(item.path("discoveredAt"));
                discovered.put(id, new Discovered(List.copyOf(models), discoveredAt == null ? "" : discoveredAt, baseUrl));
                if (!baseUrl.isBlank()) resolvedBaseUrl.put(id, baseUrl);
            }
        } catch (Exception ignored) {
            // A malformed cache is ignored; discovery will refill it.
        }
    }

    private void loadPreferences() {
        Path file = preferencesFile();
        if (!Files.isRegularFile(file)) return;
        try {
            JsonNode root = mapper.readTree(Files.readString(file));
            for (JsonNode provider : root.path("providers")) {
                String providerId = provider.path("id").asText("");
                if (providerId.isBlank()) continue;
                Map<String, ModelPreference> preferences = new ConcurrentHashMap<>();
                for (JsonNode model : provider.path("models")) {
                    String modelId = model.path("id").asText("");
                    if (modelId.isBlank()) continue;
                    Long context = jsonLong(model.path("contextLength"));
                    Boolean multimodal = nullableBoolean(model.path("multimodal"));
                    Boolean selected = nullableBoolean(model.path("selected"));
                    Integer costStars = jsonInt(model.path("costStars"));
                    Integer performanceStars = jsonInt(model.path("performanceStars"));
                    if (costStars != null && (costStars < 1 || costStars > 10)) costStars = null;
                    if (performanceStars != null && (performanceStars < 1 || performanceStars > 10)) performanceStars = null;
                    if (context != null || multimodal != null || selected != null || costStars != null || performanceStars != null) {
                        preferences.put(modelId, new ModelPreference(context, multimodal, selected, costStars, performanceStars));
                    }
                }
                if (!preferences.isEmpty()) modelPreferences.put(providerId, preferences);
            }
        } catch (Exception ignored) {
            // Preferences can be re-entered from the UI; do not block startup.
        }
    }

    /**
     * 0.0.5.2 preview treated every discovered model as a chat option. Preserve that behavior when a
     * legacy workRoot is upgraded, then write explicit selection flags so later discoveries can default to off.
     */
    private void migrateLegacySelections() {
        boolean changed = false;
        for (Map<String, ModelPreference> preferences : modelPreferences.values()) {
            for (Map.Entry<String, ModelPreference> entry : preferences.entrySet()) {
                ModelPreference current = entry.getValue();
                if (current.selected() == null) {
                    entry.setValue(new ModelPreference(current.contextLength(), current.multimodal(), true,
                            current.costStars(), current.performanceStars()));
                    changed = true;
                }
            }
        }
        for (Map.Entry<String, Discovered> entry : discovered.entrySet()) {
            Map<String, ModelPreference> preferences = modelPreferences.computeIfAbsent(entry.getKey(), key -> new ConcurrentHashMap<>());
            for (ModelCapability model : entry.getValue().models()) {
                if (!preferences.containsKey(model.id())) {
                    preferences.put(model.id(), new ModelPreference(null, null, true, null, null));
                    changed = true;
                }
            }
        }
        if (changed || !Files.isRegularFile(preferencesFile())) {
            try {
                persistPreferences();
            } catch (Exception ignored) {
                // A read-only workRoot still serves the defaults; later saves report the write failure.
            }
        }
    }

    private synchronized void seedDiscoveryPreferences(String providerId, List<ModelCapability> models) {
        Map<String, ModelPreference> preferences = modelPreferences.computeIfAbsent(providerId, key -> new ConcurrentHashMap<>());
        boolean changed = false;
        for (ModelCapability model : models) {
            if (!preferences.containsKey(model.id())) {
                preferences.put(model.id(), new ModelPreference(null, null, false, null, null));
                changed = true;
            }
        }
        if (changed) {
            persistPreferences();
        }
    }

    private Map<String, Object> capabilityMap(ModelCapability model) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", model.id());
        item.put("ownedBy", model.ownedBy());
        item.put("contextLength", model.contextLength());
        item.put("inputModalities", model.inputModalities());
        item.put("reasoningEfforts", model.reasoningEfforts());
        item.put("defaultReasoningEffort", model.defaultReasoningEffort());
        item.put("status", model.status());
        item.put("metadata", model.metadata());
        return item;
    }

    private static Long jsonLong(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        if (node.isNumber()) return node.asLong();
        String text = node.asText("").trim();
        if (text.isEmpty()) return null;
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Integer jsonInt(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        if (node.isNumber()) return node.asInt();
        String text = node.asText("").trim();
        if (text.isEmpty()) return null;
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        String text = node.asText("").trim();
        return text.isEmpty() ? null : text;
    }

    private static List<String> textList(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                if (item.isString() && !item.asText().isBlank()) values.add(item.asText());
            }
        }
        return List.copyOf(values);
    }

    private static Boolean nullableBoolean(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        if (node.isBoolean()) return node.asBoolean();
        String text = node.asText("").trim().toLowerCase(Locale.ROOT);
        if (text.equals("true")) return true;
        if (text.equals("false")) return false;
        return null;
    }

    public synchronized List<ModelSource> sources() {
        List<ModelSource> all = new ArrayList<>();
        for (ModelSource builtIn : builtIns) {
            all.add(builtInOverrides.getOrDefault(builtIn.id(), builtIn));
        }
        all.addAll(custom.values());
        return List.copyOf(all);
    }

    public synchronized ModelSource source(String id) {
        return sources().stream().filter(item -> item.id().equals(id)).findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MODEL_PROVIDER_NOT_FOUND", "模型源不存在: " + id));
    }

    public synchronized ModelSource findSource(String id) {
        return sources().stream().filter(item -> item.id().equals(id)).findFirst().orElse(null);
    }

    public synchronized boolean isModelSelected(String providerId, String modelId) {
        ModelPreference preference = modelPreferences.getOrDefault(providerId, Map.of()).get(modelId);
        return preference != null && Boolean.TRUE.equals(preference.selected());
    }

    public synchronized ModelSource upsert(Map<String, Object> body) {
        if (body == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "request不能为空");
        }
        String id = String.valueOf(body.getOrDefault("id", "")).trim();
        if (!ID.matcher(id).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "id必须为字母数字开头，仅含字母数字/._-，最长64");
        }
        ModelSource existing = sources().stream().filter(item -> item.id().equals(id)).findFirst().orElse(null);
        boolean builtIn = existing != null && existing.builtIn();
        String type = String.valueOf(body.getOrDefault("type", existing == null ? "openai-compatible" : existing.type()));
        if (!"openai-compatible".equals(type)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "本版仅内置openai-compatible连接器；插件ModelProvider由插件注册");
        }
        String baseUrl;
        try {
            String rawBaseUrl = body.containsKey("baseUrl") ? String.valueOf(body.get("baseUrl"))
                    : existing == null ? "" : existing.baseUrl();
            baseUrl = normalizeBaseUrl(rawBaseUrl);
            validateBaseUrl(baseUrl);
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "baseUrl必须为http://或https://地址");
        }
        String apiKey = body.containsKey("apiKey") ? String.valueOf(body.get("apiKey") == null ? "" : body.get("apiKey")) : (existing == null ? "" : existing.apiKey());
        List<String> fallback = new ArrayList<>();
        try {
            if (body.get("fallbackBaseUrls") instanceof List<?> list) {
                for (Object item : list) {
                    if (item != null && !String.valueOf(item).isBlank()) {
                        String url = normalizeBaseUrl(String.valueOf(item));
                        validateBaseUrl(url);
                        fallback.add(url);
                    }
                }
            } else if (existing != null) {
                fallback.addAll(existing.fallbackBaseUrls());
            }
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "fallbackBaseUrls必须为http://或https://地址");
        }
        long timeout = body.get("timeoutMs") instanceof Number number ? number.longValue() : (existing == null ? DEFAULT_TIMEOUT_MS : existing.timeoutMs());
        if (timeout < 1000 || timeout > 1800000) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "timeoutMs必须在1000..1800000");
        }
        String displayName = body.get("displayName") == null ? (existing == null ? id : existing.displayName())
                : String.valueOf(body.get("displayName"));
        boolean enabled = body.get("enabled") instanceof Boolean value ? value : (existing == null || existing.enabled());
        ModelSource next = new ModelSource(id, displayName, type, baseUrl, apiKey, fallback, timeout, builtIn, enabled);
        if (builtIn) {
            builtInOverrides.put(id, next);
        } else {
            custom.put(id, next);
        }
        persist();
        boolean endpointChanged = existing != null
                && (!existing.baseUrl().equals(baseUrl) || !existing.fallbackBaseUrls().equals(List.copyOf(fallback)));
        if (endpointChanged) {
            discovered.remove(id);
            resolvedBaseUrl.remove(id);
            persistCatalog();
        }
        return next;
    }

    public synchronized void remove(String id) {
        ModelSource existing = sources().stream().filter(item -> item.id().equals(id)).findFirst().orElse(null);
        if (existing == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "MODEL_PROVIDER_NOT_FOUND", "模型源不存在: " + id);
        }
        if (existing.builtIn()) {
            throw new ApiException(HttpStatus.CONFLICT, "BUILTIN_MODEL_PROVIDER", "内置 Basalt 本地源作为样板保留，不可删除；可以编辑它的地址、SK 与回退地址");
        }
        custom.remove(id);
        persist();
        discovered.remove(id);
        resolvedBaseUrl.remove(id);
        modelPreferences.remove(id);
        persistCatalog();
        persistPreferences();
    }

    /** Plaintext apiKey is intentionally returned for early debugging (founder decision 0.0.4). */
    public Map<String, Object> sourceView(ModelSource source) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", source.id());
        item.put("displayName", source.displayName());
        item.put("type", source.type());
        item.put("baseUrl", source.baseUrl());
        item.put("fallbackBaseUrls", source.fallbackBaseUrls());
        item.put("apiKey", source.apiKey());
        item.put("apiKeyPlaintextNotice", "early-dev plaintext config; keep the workRoot config private if using a valuable key");
        item.put("timeoutMs", source.timeoutMs());
        item.put("builtIn", source.builtIn());
        item.put("enabled", source.enabled());
        Discovered cache = discovered.get(source.id());
        item.put("models", cache == null ? List.of() : cache.models().stream().map(model -> modelView(source.id(), model)).toList());
        item.put("discoveredAt", cache == null ? null : cache.discoveredAt());
        item.put("resolvedBaseUrl", resolvedBaseUrl.get(source.id()));
        item.put("sourceKind", "builtin-openai-compatible");
        return item;
    }

    private Map<String, Object> modelView(String providerId, ModelCapability model) {
        ModelPreference preference = modelPreferences.getOrDefault(providerId, Map.of()).get(model.id());
        Long autoContext = model.contextLength();
        Long context = preference != null && preference.contextLength() != null ? preference.contextLength() : autoContext;
        boolean manualMultimodal = preference != null && preference.multimodal() != null;
        boolean autoMultimodal = model.inputModalities().stream().anyMatch(value -> "image".equalsIgnoreCase(value));
        boolean multimodal = manualMultimodal ? preference.multimodal() : autoMultimodal;
        List<String> modalities = new ArrayList<>(model.inputModalities());
        if (manualMultimodal) {
            if (preference.multimodal()) {
                if (modalities.stream().noneMatch(value -> "image".equalsIgnoreCase(value))) modalities.add("image");
            } else {
                modalities.removeIf(value -> "image".equalsIgnoreCase(value));
            }
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", model.id());
        item.put("ownedBy", model.ownedBy());
        item.put("selected", preference != null && Boolean.TRUE.equals(preference.selected()));
        boolean manualCost = preference != null && preference.costStars() != null;
        boolean manualPerformance = preference != null && preference.performanceStars() != null;
        item.put("costStars", manualCost ? preference.costStars() : defaultCostStars(model.id()));
        item.put("performanceStars", manualPerformance ? preference.performanceStars() : defaultPerformanceStars(model.id()));
        item.put("costStarsSource", manualCost ? "manual" : "default");
        item.put("performanceStarsSource", manualPerformance ? "manual" : "default");
        item.put("contextLength", context);
        item.put("autoContextLength", autoContext);
        item.put("contextLengthSource", preference != null && preference.contextLength() != null ? "manual" : autoContext != null ? "provider" : "unknown");
        item.put("inputModalities", List.copyOf(modalities));
        item.put("autoInputModalities", model.inputModalities());
        item.put("multimodal", multimodal);
        item.put("autoMultimodal", autoMultimodal);
        item.put("multimodalSource", manualMultimodal ? "manual" : model.inputModalities().isEmpty() ? "unknown" : "provider");
        item.put("reasoningEfforts", model.reasoningEfforts());
        item.put("defaultReasoningEffort", model.defaultReasoningEffort());
        item.put("status", model.status());
        item.put("metadata", model.metadata());
        return item;
    }

    public synchronized Map<String, Object> updateModelPreference(String providerId, Map<String, Object> body) {
        ModelSource source = source(providerId);
        if (body == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "request不能为空");
        }
        String modelId = String.valueOf(body.getOrDefault("modelId", "")).trim();
        if (modelId.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "modelId不能为空");
        }
        ModelCapability capability = discoveredModels(providerId).stream().filter(model -> model.id().equals(modelId)).findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MODEL_NOT_DISCOVERED", "模型源尚未拉取该模型，请先拉取模型清单: " + modelId));
        ModelPreference existing = modelPreferences.getOrDefault(providerId, Map.of()).get(modelId);
        Long contextLength = existing == null ? null : existing.contextLength();
        Boolean multimodal = existing == null ? null : existing.multimodal();
        Boolean selected = existing == null ? null : existing.selected();
        boolean changed = false;
        if (body.containsKey("contextLength")) {
            changed = true;
            Object value = body.get("contextLength");
            contextLength = null;
            if (value != null && !(value instanceof String text && text.isBlank())) {
                try {
                    contextLength = value instanceof Number number ? number.longValue() : Long.parseLong(String.valueOf(value).trim());
                } catch (NumberFormatException exception) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "contextLength必须为正整数或留空");
                }
                if (contextLength < 1 || contextLength > 100_000_000L) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "contextLength必须在1..100000000");
                }
            }
        }
        if (body.containsKey("multimodal")) {
            changed = true;
            Object value = body.get("multimodal");
            multimodal = null;
            if (value instanceof Boolean bool) {
                multimodal = bool;
            } else if (value != null && !(value instanceof String text && text.isBlank())) {
                String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
                if (!text.equals("true") && !text.equals("false")) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "multimodal必须为true/false或留空");
                }
                multimodal = Boolean.parseBoolean(text);
            }
        }
        if (body.containsKey("selected")) {
            changed = true;
            Object value = body.get("selected");
            if (value instanceof Boolean bool) {
                selected = bool;
            } else {
                String text = value == null ? "" : String.valueOf(value).trim().toLowerCase(Locale.ROOT);
                if (!text.equals("true") && !text.equals("false")) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "selected必须为true/false");
                }
                selected = Boolean.parseBoolean(text);
            }
        }
        Integer costStars = existing == null ? null : existing.costStars();
        Integer performanceStars = existing == null ? null : existing.performanceStars();
        if (body.containsKey("costStars")) {
            changed = true;
            costStars = parseStars(body.get("costStars"), "costStars");
        }
        if (body.containsKey("performanceStars")) {
            changed = true;
            performanceStars = parseStars(body.get("performanceStars"), "performanceStars");
        }
        if (!changed) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID",
                    "至少提供 contextLength、multimodal、selected、costStars 或 performanceStars");
        }
        if (selected == null) selected = Boolean.FALSE;
        Map<String, ModelPreference> preferences = modelPreferences.computeIfAbsent(providerId, key -> new ConcurrentHashMap<>());
        preferences.put(modelId, new ModelPreference(contextLength, multimodal, selected, costStars, performanceStars));
        persistPreferences();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("model", modelView(providerId, capability));
        result.put("source", sourceView(source));
        return result;
    }

    public Map<String, Object> discover(String id, boolean refresh) {
        ModelSource source = source(id);
        if (!source.enabled()) {
            throw new ApiException(HttpStatus.CONFLICT, "MODEL_SOURCE_DISABLED", "模型源已停用: " + id);
        }
        Discovered cached = discovered.get(id);
        if (!refresh && cached != null) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", true);
            result.put("cached", true);
            result.put("source", sourceView(source));
            return result;
        }
        List<String> candidates = new ArrayList<>();
        candidates.add(source.baseUrl());
        candidates.addAll(source.fallbackBaseUrls());
        List<String> errors = new ArrayList<>();
        for (String baseUrl : candidates) {
            try {
                OpenAiCompatibleProvider provider = new OpenAiCompatibleProvider(mapper, source.id(), source.displayName(), baseUrl, source.apiKey(), Math.min(source.timeoutMs(), 12000));
                List<ModelCapability> models = provider.listModels();
                discovered.put(id, new Discovered(models, Instant.now().toString(), baseUrl));
                resolvedBaseUrl.put(id, baseUrl);
                seedDiscoveryPreferences(id, models);
                persistCatalog();
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("ok", true);
                result.put("cached", false);
                result.put("source", sourceView(source));
                return result;
            } catch (Exception exception) {
                errors.add(baseUrl + " -> " + exception.getMessage());
            }
        }
        throw new ApiException(HttpStatus.BAD_GATEWAY, "MODEL_DISCOVERY_FAILED", "模型源 " + id + " 不可达: " + String.join(" | ", errors), true);
    }

    public OpenAiCompatibleProvider providerFor(ModelSource source) {
        String baseUrl = resolvedBaseUrl.get(source.id());
        if (baseUrl == null) {
            discover(source.id(), false);
            baseUrl = resolvedBaseUrl.get(source.id());
        }
        return new OpenAiCompatibleProvider(mapper, source.id(), source.displayName(), baseUrl, source.apiKey(), source.timeoutMs());
    }

    public List<ModelCapability> discoveredModels(String id) {
        Discovered cache = discovered.get(id);
        return cache == null ? List.of() : cache.models();
    }

    /**
     * Known route targets: models from enabled configured sources whose list has been discovered and cached.
     * This is not a live health probe; it deliberately excludes credentials and prompt content.
     */
    public synchronized List<ModelRouteCandidate> routeCandidates() {
        List<ModelRouteCandidate> result = new ArrayList<>();
        for (ModelSource source : sources()) {
            if (!source.enabled()) {
                continue;
            }
            Discovered cache = discovered.get(source.id());
            if (cache == null) {
                continue;
            }
            for (ModelCapability model : cache.models()) {
                result.add(routeCandidate(source.id(), model));
            }
        }
        return List.copyOf(result);
    }

    private ModelRouteCandidate routeCandidate(String providerId, ModelCapability model) {
        ModelPreference preference = modelPreferences.getOrDefault(providerId, Map.of()).get(model.id());
        Long context = preference != null && preference.contextLength() != null ? preference.contextLength() : model.contextLength();
        boolean manualMultimodal = preference != null && preference.multimodal() != null;
        boolean autoMultimodal = model.inputModalities().stream().anyMatch(value -> "image".equalsIgnoreCase(value));
        boolean multimodal = manualMultimodal ? preference.multimodal() : autoMultimodal;
        boolean selected = preference != null && Boolean.TRUE.equals(preference.selected());
        int costStars = preference != null && preference.costStars() != null
                ? preference.costStars() : defaultCostStars(model.id());
        int performanceStars = preference != null && preference.performanceStars() != null
                ? preference.performanceStars() : defaultPerformanceStars(model.id());
        return new ModelRouteCandidate(providerId, "config", model.id(), context, multimodal, selected,
                costStars, performanceStars);
    }

    /**
     * Every model starts at 5/5 cost and performance stars; equal stars keep the caller's default target (no random
     * rerouting). Operators register the cheap and strong models they care about (1..10 stars). These are editable
     * routing preferences, not billing facts.
     */
    private static int defaultCostStars(String modelId) {
        return 5;
    }

    private static int defaultPerformanceStars(String modelId) {
        return 5;
    }

    private static Integer parseStars(Object value, String field) {
        if (value == null || (value instanceof String text && text.isBlank())) {
            return null;
        }
        Integer parsed = null;
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            long integral = number.longValue();
            if (Double.isFinite(raw) && raw == Math.rint(raw) && integral >= 1 && integral <= 10) {
                parsed = (int) integral;
            }
        } else {
            String text = String.valueOf(value).trim();
            try {
                int number = Integer.parseInt(text);
                if (number >= 1 && number <= 10) {
                    parsed = number;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (parsed == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", field + "必须为1..10整数或留空");
        }
        return parsed;
    }

    private static String normalizeBaseUrl(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static void validateBaseUrl(String value) {
        URI uri = URI.create(value);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https") || uri.getHost() == null) {
            throw new IllegalArgumentException("bad url");
        }
    }
}
