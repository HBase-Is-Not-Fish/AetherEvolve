package com.zhiyong.HuJing.AetherEvolve.chat;

/**
 * Atomically appended user message and streaming assistant placeholder.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public record ChatTurnResult(
        ChatMessage userMessage,
        ChatMessage assistantMessage,
        ChatConversationSummary conversation) {
}
