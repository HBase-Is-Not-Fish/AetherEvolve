package com.zhiyong.HuJing.AetherEvolve.plugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolProvider;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@Component
public class ToolRegistry {
    private static final Pattern TOOL_NAME = Pattern.compile("^[a-z][a-z0-9._-]{1,63}$");
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public record Entry(String name, ToolProvider provider, String owner, String version, boolean builtin, String generation) {
    }

    public synchronized void registerBuiltin(ToolProvider provider) {
        ToolDescriptor descriptor = validateProvider(provider);
        if (entries.containsKey(descriptor.name())) {
            throw new IllegalStateException("duplicate builtin tool " + descriptor.name());
        }
        entries.put(descriptor.name(), new Entry(descriptor.name(), provider, "core", "core", true, "builtin"));
    }

    public synchronized List<Entry> activateGeneration(String pluginId, String version, String generation, List<ToolProvider> providers) {
        if (providers == null || providers.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PLUGIN_NOT_VALID", "插件没有注册任何 ToolProvider");
        }
        Map<String, ToolProvider> candidate = new LinkedHashMap<>();
        for (ToolProvider provider : providers) {
            ToolDescriptor descriptor;
            try {
                descriptor = validateProvider(provider);
            } catch (IllegalArgumentException exception) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "PLUGIN_NOT_VALID", exception.getMessage());
            }
            if (candidate.putIfAbsent(descriptor.name(), provider) != null) {
                throw new ApiException(HttpStatus.CONFLICT, "CONTRIBUTION_KEY_CONFLICT", "插件内工具名重复: " + descriptor.name());
            }
            Entry occupied = entries.get(descriptor.name());
            if (occupied != null && !occupied.owner().equals(pluginId)) {
                throw new ApiException(HttpStatus.CONFLICT, "CONTRIBUTION_KEY_CONFLICT",
                        "工具名冲突: " + descriptor.name() + " 已由 " + occupied.owner() + " 提供");
            }
        }
        List<Entry> previous = removeOwnerInternal(pluginId);
        candidate.forEach((name, provider) -> entries.put(name, new Entry(name, provider, pluginId, version, false, generation)));
        return previous;
    }

    public synchronized List<Entry> removeOwner(String pluginId) {
        return removeOwnerInternal(pluginId);
    }

    private List<Entry> removeOwnerInternal(String pluginId) {
        List<Entry> removed = new ArrayList<>();
        entries.entrySet().removeIf(item -> {
            if (!item.getValue().builtin() && item.getValue().owner().equals(pluginId)) {
                removed.add(item.getValue());
                return true;
            }
            return false;
        });
        return removed;
    }

    public synchronized boolean removeProvider(String owner, ToolProvider provider) {
        return entries.values().removeIf(entry -> !entry.builtin() && entry.owner().equals(owner) && entry.provider() == provider);
    }

    public synchronized List<Entry> all() {
        return List.copyOf(entries.values());
    }

    public synchronized Entry find(String name) {
        return entries.get(name);
    }

    private ToolDescriptor validateProvider(ToolProvider provider) {
        if (provider == null) {
            throw new IllegalArgumentException("ToolProvider is null");
        }
        ToolDescriptor descriptor = provider.descriptor();
        if (descriptor == null || descriptor.name() == null || !TOOL_NAME.matcher(descriptor.name()).matches()) {
            throw new IllegalArgumentException("invalid tool name");
        }
        try {
            JsonSchemaSupport.validateSchema(descriptor.inputSchema());
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("invalid input schema for " + descriptor.name() + ": " + exception.getMessage());
        }
        return descriptor;
    }
}
