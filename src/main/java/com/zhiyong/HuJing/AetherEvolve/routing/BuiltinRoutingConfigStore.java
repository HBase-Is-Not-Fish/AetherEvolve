package com.zhiyong.HuJing.AetherEvolve.routing;

import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.annotation.PostConstruct;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import tools.jackson.databind.ObjectMapper;

/**
 * Plain JSON store for the built-in complexity routing tier models, source and thresholds.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
@Component
public class BuiltinRoutingConfigStore {
    private static final Logger log = LoggerFactory.getLogger(BuiltinRoutingConfigStore.class);
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;
    private volatile BuiltinRoutingConfig config;
    private volatile String loadError;

    public BuiltinRoutingConfigStore(WorkRoot workRoot, ObjectMapper mapper) {
        this.workRoot = workRoot;
        this.mapper = mapper;
    }

    @PostConstruct
    public synchronized void init() {
        Path file = file();
        try {
            Files.createDirectories(file.getParent());
            if (Files.isRegularFile(file)) {
                BuiltinRoutingConfig loaded = mapper.readValue(Files.readString(file, StandardCharsets.UTF_8), BuiltinRoutingConfig.class);
                config = loaded;
                log.info("routing.config.loaded path={} enabled={} maxSimpleChars={} maxSimpleMessages={} keywords={}", file,
                        loaded.enabled(), loaded.maxSimpleChars(), loaded.maxSimpleMessages(), loaded.complexKeywords().size());
            } else {
                config = BuiltinRoutingConfig.defaults();
                persist(config);
                log.info("routing.config.created path={} maxSimpleChars={} maxSimpleMessages={} keywords={}", file,
                        config.maxSimpleChars(), config.maxSimpleMessages(), config.complexKeywords().size());
            }
        } catch (Exception exception) {
            loadError = exception.getClass().getSimpleName() + ": " + exception.getMessage();
            config = BuiltinRoutingConfig.defaults();
            log.warn("routing.config.load.failed path={} fallback=default reason={}", file, exception.toString());
        }
    }

    public BuiltinRoutingConfig current() {
        return config;
    }

    public String loadError() {
        return loadError;
    }

    public synchronized BuiltinRoutingConfig update(Map<String, Object> body) {
        if (body == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ROUTING_CONFIG_INVALID", "request不能为空");
        }
        BuiltinRoutingConfig existing = config;
        boolean enabled = existing.enabled();
        int maxSimpleChars = existing.maxSimpleChars();
        int maxSimpleMessages = existing.maxSimpleMessages();
        boolean complexIfTools = existing.complexIfTools();
        boolean complexIfImages = existing.complexIfImages();
        List<String> complexKeywords = existing.complexKeywords();
        if (body.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ROUTING_CONFIG_INVALID", "至少提供一个配置项");
        }
        for (String key : body.keySet()) {
            Object value = body.get(key);
            switch (key) {
                case "enabled" -> enabled = requiredBoolean(value, key);
                case "maxSimpleChars" -> maxSimpleChars = requiredInt(value, key, 1, 1_000_000);
                case "maxSimpleMessages" -> maxSimpleMessages = requiredInt(value, key, 1, 1000);
                case "complexIfTools" -> complexIfTools = requiredBoolean(value, key);
                case "complexIfImages" -> complexIfImages = requiredBoolean(value, key);
                case "complexKeywords" -> complexKeywords = parseKeywords(value);
                default -> throw new ApiException(HttpStatus.BAD_REQUEST, "ROUTING_CONFIG_INVALID", "不支持的配置项: " + key);
            }
        }
        BuiltinRoutingConfig next;
        try {
            next = new BuiltinRoutingConfig(enabled, maxSimpleChars, maxSimpleMessages, complexIfTools, complexIfImages,
                    complexKeywords);
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ROUTING_CONFIG_INVALID", exception.getMessage());
        }
        try {
            persist(next);
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "ROUTING_CONFIG_SAVE_FAILED",
                    "保存路由配置失败: " + exception.getMessage());
        }
        config = next;
        loadError = null;
        log.info("routing.config.updated enabled={} maxSimpleChars={} maxSimpleMessages={} keywords={}",
                next.enabled(), next.maxSimpleChars(), next.maxSimpleMessages(), next.complexKeywords().size());
        return next;
    }

    public Map<String, Object> view() {
        BuiltinRoutingConfig current = config;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", current.enabled());
        result.put("maxSimpleChars", current.maxSimpleChars());
        result.put("maxSimpleMessages", current.maxSimpleMessages());
        result.put("complexIfTools", current.complexIfTools());
        result.put("complexIfImages", current.complexIfImages());
        result.put("complexKeywords", current.complexKeywords());
        result.put("loadError", loadError);
        return result;
    }

    private List<String> parseKeywords(Object raw) {
        if (!(raw instanceof List<?> list)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ROUTING_CONFIG_INVALID", "complexKeywords必须是字符串数组");
        }
        List<String> keywords = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof String text) || text.isBlank()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "ROUTING_CONFIG_INVALID", "complexKeywords条目必须是非空字符串");
            }
            keywords.add(text);
        }
        return keywords;
    }

    private static boolean requiredBoolean(Object raw, String key) {
        if (!(raw instanceof Boolean value)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ROUTING_CONFIG_INVALID", key + "必须为true/false");
        }
        return value;
    }

    private static String requiredString(Object raw, String key, int max) {
        if (!(raw instanceof String text) || text.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ROUTING_CONFIG_INVALID", key + "必须是非空字符串");
        }
        String trimmed = text.trim();
        if (trimmed.length() > max) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ROUTING_CONFIG_INVALID", key + "过长");
        }
        return trimmed;
    }

    private static int requiredInt(Object raw, String key, int min, int max) {
        if (!(raw instanceof Number number)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ROUTING_CONFIG_INVALID", key + "必须为整数");
        }
        double value = number.doubleValue();
        long integral = number.longValue();
        if (!Double.isFinite(value) || value != Math.rint(value) || integral < min || integral > max) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ROUTING_CONFIG_INVALID", key + "必须在" + min + ".." + max);
        }
        return (int) integral;
    }

    private Path file() {
        return workRoot.path().resolve(".aether/routing/router.json");
    }

    private void persist(BuiltinRoutingConfig value) throws Exception {
        Path file = file();
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), ".routing-", ".tmp");
        try {
            mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), value);
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
