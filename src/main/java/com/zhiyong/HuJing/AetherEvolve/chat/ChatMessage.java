package com.zhiyong.HuJing.AetherEvolve.chat;

import java.util.List;

/**
 * Server-persisted chat message. The user id is kept on every row for the future multi-user edition.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public record ChatMessage(
        String id,
        String conversationId,
        String userId,
        String role,
        String content,
        String reasoning,
        String status,
        String createdAt,
        String model,
        String providerId,
        String callId,
        Long durationMs,
        Object usage,
        String error,
        String errorCode,
        List<ChatAttachment> attachments,
        int sortOrder) {
}
