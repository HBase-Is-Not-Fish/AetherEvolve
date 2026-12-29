package com.zhiyong.HuJing.AetherEvolve.chat;

/**
 * Inline image attachment persisted with a chat message.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public record ChatAttachment(String name, String mimeType, String dataUrl) {
}
