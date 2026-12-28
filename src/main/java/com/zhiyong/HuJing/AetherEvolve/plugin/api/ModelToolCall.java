package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record ModelToolCall(String id, String type, String name, String argumentsJson) {
    public ModelToolCall {
        type = type == null || type.isBlank() ? "function" : type;
        argumentsJson = argumentsJson == null ? "{}" : argumentsJson;
    }
}
