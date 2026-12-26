package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public interface PluginLogger {
    void debug(String message);

    void info(String message);

    void warn(String message);

    void error(String message);
}
