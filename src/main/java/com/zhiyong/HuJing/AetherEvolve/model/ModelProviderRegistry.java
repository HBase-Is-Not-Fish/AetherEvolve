package com.zhiyong.HuJing.AetherEvolve.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProviderDescriptor;

/**
 * Slot registry for plugin-provided ModelProviders. Built-in OpenAI/Basalt configs live in ModelConfigurationStore.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Service
public class ModelProviderRegistry {
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$");
    private final Map<String, Entry> providers = new LinkedHashMap<>();

    public record Entry(String owner, String generation, ModelProvider provider) {
    }

    public synchronized void activateGeneration(String owner, String generation, List<ModelProvider> candidates) {
        Map<String, Entry> next = new LinkedHashMap<>();
        for (Map.Entry<String, Entry> existing : providers.entrySet()) {
            if (!existing.getValue().owner.equals(owner)) {
                next.put(existing.getKey(), existing.getValue());
            }
        }
        for (ModelProvider provider : candidates) {
            ModelProviderDescriptor descriptor = provider.descriptor();
            if (descriptor == null || descriptor.name() == null || !NAME.matcher(descriptor.name()).matches()) {
                throw new IllegalArgumentException("无效的ModelProvider name");
            }
            if (next.containsKey(descriptor.name())) {
                throw new IllegalArgumentException("ModelProvider名称冲突: " + descriptor.name());
            }
            next.put(descriptor.name(), new Entry(owner, generation, provider));
        }
        providers.clear();
        providers.putAll(next);
    }

    public synchronized void removeProvider(String owner, ModelProvider provider) {
        providers.entrySet().removeIf(entry -> entry.getValue().owner.equals(owner) && entry.getValue().provider == provider);
    }

    public synchronized void removeOwner(String owner) {
        providers.entrySet().removeIf(entry -> entry.getValue().owner.equals(owner));
    }

    public synchronized ModelProvider find(String name) {
        Entry entry = providers.get(name);
        return entry == null ? null : entry.provider;
    }

    public synchronized List<Map<String, Object>> describe() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Entry entry : providers.values()) {
            ModelProviderDescriptor descriptor = entry.provider().descriptor();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", descriptor.name());
            item.put("displayName", descriptor.displayName());
            item.put("apiStyle", descriptor.apiStyle());
            item.put("description", descriptor.description());
            item.put("owner", entry.owner());
            item.put("source", "plugin");
            result.add(item);
        }
        return result;
    }
}
