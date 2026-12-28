package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record ModelProviderDescriptor(String name, String displayName, String apiStyle, String description) {
    public ModelProviderDescriptor {
        if (name == null || name.isBlank() || displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("model provider name/displayName is required");
        }
        apiStyle = apiStyle == null || apiStyle.isBlank() ? "openai-completions" : apiStyle;
        description = description == null ? "" : description;
    }
}
