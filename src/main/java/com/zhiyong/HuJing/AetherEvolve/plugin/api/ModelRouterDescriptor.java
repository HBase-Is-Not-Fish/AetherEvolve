package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public record ModelRouterDescriptor(String name, String displayName, String description) {
    public ModelRouterDescriptor {
        if (name == null || name.isBlank() || displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("model router name/displayName is required");
        }
        description = description == null ? "" : description;
    }
}
