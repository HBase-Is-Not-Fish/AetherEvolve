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
    private final Map<String, ModelSource> custom = new LinkedHashMap<>();
    private final Map<String, Discovered> discovered = new ConcurrentHashMap<>();
    private final Map<String, String> resolvedBaseUrl = new ConcurrentHashMap<>();

    private record Discovered(List<ModelCapability> models, String discoveredAt, String baseUrl) {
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
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            JsonNode root = mapper.readTree(Files.readString(file));
            for (JsonNode node : root.path("providers")) {
                ModelSource source = parseStored(node);
                if (source != null && !source.builtIn()) {
                    custom.put(source.id(), source);
                }
            }
        } catch (Exception ignored) {
            // A malformed local config must not stop the core; the file is plaintext and can be repaired/deleted.
        }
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
                fallback, timeout, false, node.path("enabled").asBoolean(true));
    }

    private Path providersFile() {
        return workRoot.path().resolve(".aether/models/providers.json");
    }

    private synchronized void persist() {
        try {
            Path file = providersFile();
            Files.createDirectories(file.getParent());
            List<Map<String, Object>> items = new ArrayList<>();
            for (ModelSource source : custom.values()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", source.id());
                item.put("displayName", source.displayName());
                item.put("type", source.type());
                item.put("baseUrl", source.baseUrl());
                item.put("apiKey", source.apiKey());
                item.put("fallbackBaseUrls", source.fallbackBaseUrls());
                item.put("timeoutMs", source.timeoutMs());
                item.put("enabled", source.enabled());
                items.add(item);
            }
            byte[] bytes = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("version", 1, "providers", items)).getBytes(StandardCharsets.UTF_8);
            Path tmp = file.resolveSibling("providers.json.tmp-" + ProcessHandle.current().pid());
            Files.write(tmp, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "MODEL_CONFIG_SAVE_FAILED", "保存明文模型配置失败: " + exception.getMessage());
        }
    }

    public synchronized List<ModelSource> sources() {
        List<ModelSource> all = new ArrayList<>(builtIns);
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

    public synchronized ModelSource upsert(Map<String, Object> body) {
        if (body == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "request不能为空");
        }
        String id = String.valueOf(body.getOrDefault("id", "")).trim();
        if (!ID.matcher(id).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "id必须为字母数字开头，仅含字母数字/._-，最长64");
        }
        ModelSource existing = sources().stream().filter(item -> item.id().equals(id)).findFirst().orElse(null);
        if (existing != null && existing.builtIn()) {
            throw new ApiException(HttpStatus.CONFLICT, "BUILTIN_MODEL_PROVIDER", "内置Basalt预设不可修改；可用环境属性覆盖默认地址或新建自定义源");
        }
        String type = String.valueOf(body.getOrDefault("type", "openai-compatible"));
        if (!"openai-compatible".equals(type)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "本版仅内置openai-compatible连接器；插件ModelProvider由插件注册");
        }
        String baseUrl;
        try {
            baseUrl = normalizeBaseUrl(String.valueOf(body.get("baseUrl")));
            validateBaseUrl(baseUrl);
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "baseUrl必须为http://或https://地址");
        }
        String apiKey = body.containsKey("apiKey") ? String.valueOf(body.get("apiKey") == null ? "" : body.get("apiKey")) : (existing == null ? "" : existing.apiKey());
        List<String> fallback = new ArrayList<>();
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
        long timeout = body.get("timeoutMs") instanceof Number number ? number.longValue() : (existing == null ? DEFAULT_TIMEOUT_MS : existing.timeoutMs());
        if (timeout < 1000 || timeout > 1800000) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_CONFIG_INVALID", "timeoutMs必须在1000..1800000");
        }
        String displayName = String.valueOf(body.getOrDefault("displayName", existing == null ? id : existing.displayName()));
        boolean enabled = body.get("enabled") instanceof Boolean value ? value : (existing == null || existing.enabled());
        ModelSource next = new ModelSource(id, displayName, type, baseUrl, apiKey, fallback, timeout, false, enabled);
        custom.put(id, next);
        persist();
        discovered.remove(id);
        resolvedBaseUrl.remove(id);
        return next;
    }

    public synchronized void remove(String id) {
        ModelSource existing = sources().stream().filter(item -> item.id().equals(id)).findFirst().orElse(null);
        if (existing == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "MODEL_PROVIDER_NOT_FOUND", "模型源不存在: " + id);
        }
        if (existing.builtIn()) {
            throw new ApiException(HttpStatus.CONFLICT, "BUILTIN_MODEL_PROVIDER", "内置Basalt预设不可删除");
        }
        custom.remove(id);
        persist();
        discovered.remove(id);
        resolvedBaseUrl.remove(id);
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
        item.put("models", cache == null ? List.of() : cache.models());
        item.put("discoveredAt", cache == null ? null : cache.discoveredAt());
        item.put("resolvedBaseUrl", resolvedBaseUrl.get(source.id()));
        item.put("sourceKind", "builtin-openai-compatible");
        return item;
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
