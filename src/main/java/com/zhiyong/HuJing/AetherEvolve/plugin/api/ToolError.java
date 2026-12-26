package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public record ToolError(String code, String message, boolean retryable) {
}
