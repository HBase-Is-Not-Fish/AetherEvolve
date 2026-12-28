package com.zhiyong.HuJing.AetherEvolve.pricing;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingPolicy;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingPolicyDescriptor;

/**
 * Single-active PricingPolicy slot with built-in table fallback handled by PricingService.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Service
public class PricingPolicyRegistry {
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$");
    private Entry active;

    public record Entry(String owner, String pluginVersion, String generation, PricingPolicy policy) {
        public String source() {
            return "plugin:" + owner + "@" + pluginVersion + ":" + policy.descriptor().name();
        }
    }

    public synchronized void activateGeneration(String owner, String version, String generation, List<PricingPolicy> candidates) {
        if (candidates != null && candidates.size() > 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PRICING_POLICY_INVALID", "一个插件最多注册一个 PricingPolicy");
        }
        PricingPolicy candidate = candidates == null || candidates.isEmpty() ? null : candidates.get(0);
        if (candidate == null) {
            if (active != null && active.owner().equals(owner)) {
                active = null;
            }
            return;
        }
        PricingPolicyDescriptor descriptor = candidate.descriptor();
        if (descriptor == null || !NAME.matcher(descriptor.name()).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PRICING_POLICY_INVALID", "无效的 PricingPolicy name");
        }
        if (active != null && !active.owner().equals(owner)) {
            throw new ApiException(HttpStatus.CONFLICT, "PRICING_POLICY_OCCUPIED",
                    "PricingPolicy 已被插件占用: " + active.owner());
        }
        active = new Entry(owner, version, generation, candidate);
    }

    public synchronized void removeProvider(String owner, PricingPolicy policy) {
        if (active != null && active.owner().equals(owner) && active.policy() == policy) {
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
        PricingPolicyDescriptor descriptor = active.policy().descriptor();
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
