package com.zhiyong.HuJing.AetherEvolve.routing;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouter;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouterDescriptor;

/**
 * Single-active ModelRouter slot. Built-in single-source routing stays in ModelService as the permanent baseline;
 * an active plugin may choose a different target, and failures always fall back to that baseline.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
@Service
public class ModelRouterRegistry {
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$");
    private Entry active;

    public record Entry(String owner, String pluginVersion, String generation, ModelRouter router) {
        public String source() {
            return "plugin:" + owner + "@" + pluginVersion + ":" + router.descriptor().name();
        }
    }

    public synchronized void activateGeneration(String owner, String version, String generation, List<ModelRouter> candidates) {
        if (candidates != null && candidates.size() > 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_ROUTER_INVALID", "一个插件最多注册一个 ModelRouter");
        }
        ModelRouter candidate = candidates == null || candidates.isEmpty() ? null : candidates.get(0);
        if (candidate == null) {
            if (active != null && active.owner().equals(owner)) {
                active = null;
            }
            return;
        }
        ModelRouterDescriptor descriptor = candidate.descriptor();
        if (descriptor == null || !NAME.matcher(descriptor.name()).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_ROUTER_INVALID", "无效的 ModelRouter name");
        }
        if (active != null && !active.owner().equals(owner)) {
            throw new ApiException(HttpStatus.CONFLICT, "MODEL_ROUTER_OCCUPIED",
                    "ModelRouter 已被插件占用: " + active.owner());
        }
        active = new Entry(owner, version, generation, candidate);
    }

    public synchronized void removeProvider(String owner, ModelRouter router) {
        if (active != null && active.owner().equals(owner) && active.router() == router) {
            active = null;
        }
    }

    public synchronized void removeOwner(String owner) {
        if (active != null && active.owner().equals(owner)) {
            active = null;
        }
    }

    public synchronized Entry active() {
        return active;
    }

    public synchronized Map<String, Object> describe() {
        if (active == null) {
            return null;
        }
        ModelRouterDescriptor descriptor = active.router().descriptor();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", descriptor.name());
        result.put("displayName", descriptor.displayName());
        result.put("description", descriptor.description());
        result.put("owner", active.owner());
        result.put("pluginVersion", active.pluginVersion());
        result.put("source", active.source());
        return result;
    }
}
