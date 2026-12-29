package com.zhiyong.HuJing.AetherEvolve.chat;

/**
 * Lightweight conversation list item; message bodies and image data stay out of the list payload.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public record ChatConversationSummary(
        String id,
        String userId,
        String title,
        String createdAt,
        String updatedAt,
        int messageCount,
        String lastMessagePreview) {
}
