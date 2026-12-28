package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record PricingPolicyDescriptor(String name, String displayName, String description) {
    public PricingPolicyDescriptor {
        if (name == null || name.isBlank() || displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("pricing policy name/displayName is required");
        }
        description = description == null ? "" : description;
    }
}
