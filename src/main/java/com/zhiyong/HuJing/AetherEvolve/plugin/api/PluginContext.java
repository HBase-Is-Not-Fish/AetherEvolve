package com.zhiyong.HuJing.AetherEvolve.plugin.api;

import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public interface PluginContext {
    String pluginId();

    String pluginVersion();

    Map<String, Object> config();

    PluginLogger logger();

    UsageReporter usage();

    ExecutorService executor();

    Registration register(ToolProvider provider);

    Registration register(ModelProvider provider);

    Registration register(PricingPolicy provider);

    Registration register(ModelRouter router);
}
