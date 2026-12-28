package com.zhiyong.HuJing.AetherEvolve.model;

import java.util.List;

/**
 * Early 0.0.4.0 model source config. API keys are intentionally plaintext for debugging per founder direction.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record ModelSource(String id, String displayName, String type, String baseUrl, String apiKey,
                          List<String> fallbackBaseUrls, long timeoutMs, boolean builtIn, boolean enabled) {
    public ModelSource {
        fallbackBaseUrls = fallbackBaseUrls == null ? List.of() : List.copyOf(fallbackBaseUrls);
        apiKey = apiKey == null ? "" : apiKey;
    }
}
