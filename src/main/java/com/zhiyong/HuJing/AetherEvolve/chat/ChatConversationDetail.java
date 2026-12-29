package com.zhiyong.HuJing.AetherEvolve.chat;

import java.util.List;

/**
 * Full server-side conversation with ordered messages.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public record ChatConversationDetail(
        String id,
        String userId,
        String title,
        String createdAt,
        String updatedAt,
        int messageCount,
        List<ChatMessage> messages) {
}
