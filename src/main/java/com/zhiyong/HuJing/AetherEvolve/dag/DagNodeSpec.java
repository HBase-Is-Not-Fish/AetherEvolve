package com.zhiyong.HuJing.AetherEvolve.dag;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public record DagNodeSpec(
        String id,
        String title,
        String kind,
        List<String> dependsOn,
        String toolName,
        Map<String, Object> arguments,
        Long timeoutMs,
        Long durationMs) {

    public DagNodeSpec {
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
        arguments = arguments == null ? new LinkedHashMap<>() : new LinkedHashMap<>(arguments);
    }
}
