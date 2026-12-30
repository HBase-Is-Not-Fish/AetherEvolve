package com.zhiyong.HuJing.AetherEvolve.dag;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable node definition inside a DAG plan.
 *
 * <p>0.0.8.0 added the retry policy fields. They are nullable so that plans
 * persisted by 0.0.2.0..0.0.7.0 (which only contain the first eight fields)
 * still deserialize; the executor resolves defaults per node kind.</p>
 *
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
        Long durationMs,
        Integer maxAttempts,
        Long retryBackoffMs,
        Long retryBackoffMaxMs,
        Boolean retryUnsafe) {

    public DagNodeSpec {
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
        arguments = arguments == null ? new LinkedHashMap<>() : new LinkedHashMap<>(arguments);
    }

    /** Source-compatible constructor for plans/tests written before 0.0.8.0. */
    public DagNodeSpec(String id, String title, String kind, List<String> dependsOn, String toolName,
                       Map<String, Object> arguments, Long timeoutMs, Long durationMs) {
        this(id, title, kind, dependsOn, toolName, arguments, timeoutMs, durationMs, null, null, null, null);
    }
}
