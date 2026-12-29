package com.zhiyong.HuJing.AetherEvolve.chat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Server-side chat history in its own SQLite database. Every query is scoped by user_id; the open-source
 * edition currently has one user, while the schema is ready for the commercial RBAC edition.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
@Component
public class ChatStore {
    private static final Logger log = LoggerFactory.getLogger(ChatStore.class);
    private static final int MAX_ATTACHMENTS = 6;
    private static final long MAX_IMAGE_BYTES = 5L * 1024 * 1024;
    private static final long MAX_TOTAL_IMAGE_BYTES = 18L * 1024 * 1024;
    private static final int MAX_USER_TEXT = 200_000;
    private static final int MAX_ASSISTANT_TEXT = 2_000_000;
    private static final int MAX_REASONING_TEXT = 1_000_000;
    private static final int MAX_TITLE = 48;
    private static final Pattern DATA_URL = Pattern.compile(
            "^data:(image/(?:png|jpeg|jpg|webp|gif));base64,([A-Za-z0-9+/=\\r\\n]+)$", Pattern.CASE_INSENSITIVE);
    private static final Set<String> STATUSES = Set.of("streaming", "done", "stopped", "error");
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;
    private Connection connection;

    public ChatStore(WorkRoot workRoot, ObjectMapper mapper) {
        this.workRoot = workRoot;
        this.mapper = mapper;
    }

    public Path databasePath() {
        return workRoot.path().resolve(".aether/chat/chat.sqlite");
    }

    @PostConstruct
    public synchronized void init() {
        try {
            Files.createDirectories(databasePath().getParent());
            connection = DriverManager.getConnection("jdbc:sqlite:" + databasePath());
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA foreign_keys=ON");
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS chat_conversations(
                            id TEXT PRIMARY KEY,
                            user_id TEXT NOT NULL,
                            title TEXT NOT NULL,
                            created_at TEXT NOT NULL,
                            updated_at TEXT NOT NULL
                        )
                        """);
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS chat_messages(
                            id TEXT PRIMARY KEY,
                            conversation_id TEXT NOT NULL,
                            user_id TEXT NOT NULL,
                            role TEXT NOT NULL,
                            content TEXT NOT NULL DEFAULT '',
                            reasoning TEXT,
                            status TEXT NOT NULL,
                            created_at TEXT NOT NULL,
                            model TEXT,
                            provider_id TEXT,
                            call_id TEXT,
                            duration_ms INTEGER,
                            usage_json TEXT,
                            error TEXT,
                            error_code TEXT,
                            attachments_json TEXT,
                            sort_order INTEGER NOT NULL
                        )
                        """);
                statement.execute("CREATE INDEX IF NOT EXISTS idx_chat_conversations_user ON chat_conversations(user_id, updated_at DESC)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_chat_messages_conversation ON chat_messages(conversation_id, sort_order)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_chat_messages_user ON chat_messages(user_id, conversation_id)");
            }
            recoverInterrupted();
            log.info("chat.store.ready path={} userScoped=true", databasePath());
        } catch (Exception exception) {
            throw new IllegalStateException("无法初始化聊天历史数据库: " + exception.getMessage(), exception);
        }
    }

    @PreDestroy
    public synchronized void shutdown() {
        if (connection == null) return;
        try {
            connection.close();
        } catch (SQLException ignored) {
        }
    }

    private void recoverInterrupted() throws SQLException {
        String message = "服务重启时生成中断，未完成的回复可能不完整";
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE chat_messages
                SET status = CASE
                        WHEN TRIM(COALESCE(content, '')) <> '' OR TRIM(COALESCE(reasoning, '')) <> '' THEN 'stopped'
                        ELSE 'error'
                    END,
                    error = CASE
                        WHEN TRIM(COALESCE(content, '')) <> '' OR TRIM(COALESCE(reasoning, '')) <> '' THEN NULL
                        ELSE ?
                    END,
                    error_code = CASE
                        WHEN TRIM(COALESCE(content, '')) <> '' OR TRIM(COALESCE(reasoning, '')) <> '' THEN NULL
                        ELSE 'CHAT_STREAM_INTERRUPTED'
                    END
                WHERE status = 'streaming'
                """)) {
            statement.setString(1, message);
            int recovered = statement.executeUpdate();
            if (recovered > 0) {
                log.warn("chat.store.recovered_interrupted count={}", recovered);
            }
        }
    }

    public synchronized List<ChatConversationSummary> list(String userId) {
        requireUser(userId);
        List<ChatConversationSummary> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT c.id, c.user_id, c.title, c.created_at, c.updated_at,
                       (SELECT COUNT(*) FROM chat_messages m
                         WHERE m.conversation_id = c.id AND m.user_id = c.user_id) AS message_count,
                       (SELECT m.content FROM chat_messages m
                         WHERE m.conversation_id = c.id AND m.user_id = c.user_id
                         ORDER BY m.sort_order DESC LIMIT 1) AS last_preview
                FROM chat_conversations c
                WHERE c.user_id = ?
                ORDER BY c.updated_at DESC, c.created_at DESC
                """)) {
            statement.setString(1, userId);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) result.add(summary(rows));
            }
        } catch (SQLException exception) {
            throw storeFailure(exception);
        }
        return List.copyOf(result);
    }

    public synchronized ChatConversationSummary summary(String userId, String conversationId) {
        requireUser(userId);
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT c.id, c.user_id, c.title, c.created_at, c.updated_at,
                       (SELECT COUNT(*) FROM chat_messages m
                         WHERE m.conversation_id = c.id AND m.user_id = c.user_id) AS message_count,
                       (SELECT m.content FROM chat_messages m
                         WHERE m.conversation_id = c.id AND m.user_id = c.user_id
                         ORDER BY m.sort_order DESC LIMIT 1) AS last_preview
                FROM chat_conversations c
                WHERE c.id = ? AND c.user_id = ?
                """)) {
            statement.setString(1, conversationId);
            statement.setString(2, userId);
            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) return summary(rows);
            }
        } catch (SQLException exception) {
            throw storeFailure(exception);
        }
        throw conversationNotFound();
    }

    public synchronized ChatConversationDetail get(String userId, String conversationId) {
        requireUser(userId);
        ChatConversationSummary summary = summary(userId, conversationId);
        List<ChatMessage> messages = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT * FROM chat_messages WHERE conversation_id = ? AND user_id = ? ORDER BY sort_order ASC")) {
            statement.setString(1, conversationId);
            statement.setString(2, userId);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) messages.add(message(rows));
            }
        } catch (SQLException exception) {
            throw storeFailure(exception);
        }
        return new ChatConversationDetail(summary.id(), summary.userId(), summary.title(), summary.createdAt(),
                summary.updatedAt(), summary.messageCount(), List.copyOf(messages));
    }

    public synchronized ChatConversationDetail create(String userId, String title) {
        requireUser(userId);
        String id = "conv-" + UUID.randomUUID();
        String now = Instant.now().toString();
        String normalized = normalizeTitle(title, "新对话");
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO chat_conversations(id, user_id, title, created_at, updated_at) VALUES(?,?,?,?,?)")) {
            statement.setString(1, id);
            statement.setString(2, userId);
            statement.setString(3, normalized);
            statement.setString(4, now);
            statement.setString(5, now);
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw storeFailure(exception);
        }
        return new ChatConversationDetail(id, userId, normalized, now, now, 0, List.of());
    }

    public synchronized ChatTurnResult appendTurn(String userId, String conversationId, Object rawContent,
                                                  Object rawAttachments, Object rawModel, Object rawProviderId) {
        requireUser(userId);
        String text = rawContent == null ? "" : String.valueOf(rawContent);
        if (text.length() > MAX_USER_TEXT) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_TOO_LONG",
                    "用户消息过长；单条最多 " + MAX_USER_TEXT + " 个字符");
        }
        List<ChatAttachment> attachments = validateAttachments(rawAttachments);
        if (text.isBlank() && attachments.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_EMPTY", "请输入文字或添加至少一张图片");
        }
        String model = requiredText(rawModel, 128, "model不能为空");
        String providerId = requiredText(rawProviderId, 128, "providerId不能为空");
        String now = Instant.now().toString();
        String userMessageId = "msg-" + UUID.randomUUID();
        String assistantMessageId = "msg-" + UUID.randomUUID();
        int userOrder;
        int assistantOrder;
        try {
            connection.setAutoCommit(false);
            String currentTitle;
            try (PreparedStatement lookup = connection.prepareStatement(
                    "SELECT title FROM chat_conversations WHERE id = ? AND user_id = ?")) {
                lookup.setString(1, conversationId);
                lookup.setString(2, userId);
                try (ResultSet rows = lookup.executeQuery()) {
                    if (!rows.next()) throw conversationNotFound();
                    currentTitle = rows.getString("title");
                }
            }
            try (PreparedStatement order = connection.prepareStatement(
                    "SELECT COALESCE(MAX(sort_order), -1) + 1 FROM chat_messages WHERE conversation_id = ? AND user_id = ?")) {
                order.setString(1, conversationId);
                order.setString(2, userId);
                try (ResultSet rows = order.executeQuery()) {
                    userOrder = rows.next() ? rows.getInt(1) : 0;
                }
            }
            assistantOrder = userOrder + 1;
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO chat_messages(
                        id, conversation_id, user_id, role, content, reasoning, status, created_at,
                        model, provider_id, call_id, duration_ms, usage_json, error, error_code,
                        attachments_json, sort_order
                    ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """)) {
                insert.setString(1, userMessageId);
                insert.setString(2, conversationId);
                insert.setString(3, userId);
                insert.setString(4, "user");
                insert.setString(5, text);
                insert.setNull(6, Types.VARCHAR);
                insert.setString(7, "done");
                insert.setString(8, now);
                insert.setNull(9, Types.VARCHAR);
                insert.setNull(10, Types.VARCHAR);
                insert.setNull(11, Types.VARCHAR);
                insert.setNull(12, Types.INTEGER);
                insert.setNull(13, Types.VARCHAR);
                insert.setNull(14, Types.VARCHAR);
                insert.setNull(15, Types.VARCHAR);
                insert.setString(16, mapper.writeValueAsString(attachments));
                insert.setInt(17, userOrder);
                insert.executeUpdate();

                insert.setString(1, assistantMessageId);
                insert.setString(4, "assistant");
                insert.setString(5, "");
                insert.setString(7, "streaming");
                insert.setString(9, model);
                insert.setString(10, providerId);
                insert.setString(16, "[]");
                insert.setInt(17, assistantOrder);
                insert.executeUpdate();
            }
            String nextTitle = isDefaultTitle(currentTitle) ? titleFrom(text, attachments) : currentTitle;
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE chat_conversations SET title = ?, updated_at = ? WHERE id = ? AND user_id = ?")) {
                update.setString(1, nextTitle);
                update.setString(2, now);
                update.setString(3, conversationId);
                update.setString(4, userId);
                update.executeUpdate();
            }
            connection.commit();
        } catch (ApiException exception) {
            rollback();
            throw exception;
        } catch (Exception exception) {
            rollback();
            throw storeFailure(exception);
        } finally {
            restoreAutoCommit();
        }
        ChatMessage userMessage = new ChatMessage(userMessageId, conversationId, userId, "user", text, null, "done",
                now, null, null, null, null, null, null, null, attachments, userOrder);
        ChatMessage assistantMessage = new ChatMessage(assistantMessageId, conversationId, userId, "assistant", "",
                null, "streaming", now, model, providerId, null, null, null, null, null, List.of(), assistantOrder);
        return new ChatTurnResult(userMessage, assistantMessage, summary(userId, conversationId));
    }

    public synchronized ChatMessage updateMessage(String userId, String conversationId, String messageId,
                                                  Map<String, Object> patch) {
        requireUser(userId);
        if (patch == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_PATCH_INVALID", "request不能为空");
        }
        Map<String, Object> updates = new LinkedHashMap<>();
        if (patch.containsKey("content")) {
            String content = nullableText(patch.get("content"), MAX_ASSISTANT_TEXT, "content");
            if (content == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_PATCH_INVALID", "content不能为null");
            }
            updates.put("content", content);
        }
        if (patch.containsKey("reasoning")) {
            updates.put("reasoning", nullableText(patch.get("reasoning"), MAX_REASONING_TEXT, "reasoning"));
        }
        if (patch.containsKey("status")) {
            Object statusValue = patch.get("status");
            if (!(statusValue instanceof String status) || !STATUSES.contains(status)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_PATCH_INVALID",
                        "status必须为 streaming/done/stopped/error");
            }
            updates.put("status", status);
        }
        if (patch.containsKey("callId")) {
            updates.put("callId", nullableText(patch.get("callId"), 160, "callId"));
        }
        if (patch.containsKey("model")) {
            updates.put("model", patchTargetText(patch.get("model"), 128, "model"));
        }
        if (patch.containsKey("providerId")) {
            updates.put("providerId", patchTargetText(patch.get("providerId"), 128, "providerId"));
        }
        if (patch.containsKey("durationMs")) {
            updates.put("durationMs", nullableDuration(patch.get("durationMs")));
        }
        if (patch.containsKey("usage")) {
            Object usage = patch.get("usage");
            if (usage == null) {
                updates.put("usage_json", null);
            } else {
                try {
                    String json = mapper.writeValueAsString(usage);
                    if (json.length() > 200_000) {
                        throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_PATCH_INVALID", "usage数据过大");
                    }
                    updates.put("usage_json", json);
                } catch (ApiException exception) {
                    throw exception;
                } catch (Exception exception) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_PATCH_INVALID", "usage必须为JSON对象");
                }
            }
        }
        if (patch.containsKey("error")) {
            updates.put("error", nullableText(patch.get("error"), 4000, "error"));
        }
        if (patch.containsKey("errorCode")) {
            updates.put("errorCode", nullableText(patch.get("errorCode"), 200, "errorCode"));
        }
        String now = Instant.now().toString();
        try {
            connection.setAutoCommit(false);
            try (PreparedStatement lookup = connection.prepareStatement(
                    "SELECT role FROM chat_messages WHERE id = ? AND conversation_id = ? AND user_id = ?")) {
                lookup.setString(1, messageId);
                lookup.setString(2, conversationId);
                lookup.setString(3, userId);
                try (ResultSet rows = lookup.executeQuery()) {
                    if (!rows.next()) throw messageNotFound();
                    if (!"assistant".equals(rows.getString("role"))) {
                        throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_NOT_EDITABLE", "只能更新助手消息");
                    }
                }
            }
            if (!updates.isEmpty()) {
                List<String> columns = new ArrayList<>();
                List<Object> values = new ArrayList<>();
                for (Map.Entry<String, Object> update : updates.entrySet()) {
                    String column = switch (update.getKey()) {
                        case "content" -> "content";
                        case "reasoning" -> "reasoning";
                        case "status" -> "status";
                        case "callId" -> "call_id";
                        case "model" -> "model";
                        case "providerId" -> "provider_id";
                        case "durationMs" -> "duration_ms";
                        case "usage_json" -> "usage_json";
                        case "error" -> "error";
                        case "errorCode" -> "error_code";
                        default -> throw new IllegalStateException("unexpected patch column");
                    };
                    columns.add(column);
                    values.add(update.getValue());
                }
                String sql = "UPDATE chat_messages SET " + String.join(", ", columns.stream().map(item -> item + " = ?").toList())
                        + " WHERE id = ? AND conversation_id = ? AND user_id = ?";
                try (PreparedStatement update = connection.prepareStatement(sql)) {
                    for (int i = 0; i < values.size(); i++) {
                        Object value = values.get(i);
                        if (value == null) update.setNull(i + 1, Types.VARCHAR);
                        else if (value instanceof Long number) update.setLong(i + 1, number);
                        else update.setString(i + 1, String.valueOf(value));
                    }
                    update.setString(values.size() + 1, messageId);
                    update.setString(values.size() + 2, conversationId);
                    update.setString(values.size() + 3, userId);
                    update.executeUpdate();
                }
            }
            try (PreparedStatement touch = connection.prepareStatement(
                    "UPDATE chat_conversations SET updated_at = ? WHERE id = ? AND user_id = ?")) {
                touch.setString(1, now);
                touch.setString(2, conversationId);
                touch.setString(3, userId);
                touch.executeUpdate();
            }
            connection.commit();
        } catch (ApiException exception) {
            rollback();
            throw exception;
        } catch (Exception exception) {
            rollback();
            throw storeFailure(exception);
        } finally {
            restoreAutoCommit();
        }
        ChatMessage updated = messageById(userId, conversationId, messageId);
        if (updated == null) throw messageNotFound();
        return updated;
    }

    public synchronized void delete(String userId, String conversationId) {
        requireUser(userId);
        try {
            connection.setAutoCommit(false);
            try (PreparedStatement messages = connection.prepareStatement(
                    "DELETE FROM chat_messages WHERE conversation_id = ? AND user_id = ?")) {
                messages.setString(1, conversationId);
                messages.setString(2, userId);
                messages.executeUpdate();
            }
            int removed;
            try (PreparedStatement conversation = connection.prepareStatement(
                    "DELETE FROM chat_conversations WHERE id = ? AND user_id = ?")) {
                conversation.setString(1, conversationId);
                conversation.setString(2, userId);
                removed = conversation.executeUpdate();
            }
            if (removed == 0) {
                connection.rollback();
                throw conversationNotFound();
            }
            connection.commit();
        } catch (ApiException exception) {
            rollback();
            throw exception;
        } catch (Exception exception) {
            rollback();
            throw storeFailure(exception);
        } finally {
            restoreAutoCommit();
        }
    }

    private ChatMessage messageById(String userId, String conversationId, String messageId) {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT * FROM chat_messages WHERE id = ? AND conversation_id = ? AND user_id = ?")) {
            statement.setString(1, messageId);
            statement.setString(2, conversationId);
            statement.setString(3, userId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? message(rows) : null;
            }
        } catch (SQLException exception) {
            throw storeFailure(exception);
        }
    }

    private List<ChatAttachment> validateAttachments(Object raw) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_ATTACHMENT_INVALID", "attachments必须为数组");
        }
        if (list.size() > MAX_ATTACHMENTS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_ATTACHMENT_LIMIT",
                    "单条消息最多添加 " + MAX_ATTACHMENTS + " 张图片");
        }
        List<ChatAttachment> attachments = new ArrayList<>();
        long totalBytes = 0;
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_ATTACHMENT_INVALID", "图片附件必须为对象");
            }
            Object rawUrl = map.get("dataUrl");
            if (!(rawUrl instanceof String dataUrl)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_ATTACHMENT_INVALID", "图片缺少 dataUrl");
            }
            if (dataUrl.length() > 8_000_000) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_ATTACHMENT_TOO_LARGE", "单张图片过大");
            }
            Matcher matcher = DATA_URL.matcher(dataUrl);
            if (!matcher.matches()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_ATTACHMENT_INVALID",
                        "仅支持 PNG/JPEG/WebP/GIF 图片 data URL");
            }
            String mimeType = matcher.group(1).toLowerCase(Locale.ROOT);
            if (mimeType.equals("image/jpg")) mimeType = "image/jpeg";
            byte[] decoded;
            try {
                decoded = Base64.getMimeDecoder().decode(matcher.group(2));
            } catch (IllegalArgumentException exception) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_ATTACHMENT_INVALID", "图片 base64 数据无效");
            }
            if (decoded.length == 0) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_ATTACHMENT_INVALID", "图片内容为空");
            }
            if (decoded.length > MAX_IMAGE_BYTES) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_ATTACHMENT_TOO_LARGE",
                        "单张图片不能超过 " + (MAX_IMAGE_BYTES / 1024 / 1024) + "MB");
            }
            totalBytes += decoded.length;
            if (totalBytes > MAX_TOTAL_IMAGE_BYTES) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_ATTACHMENT_TOO_LARGE",
                        "单条消息图片总大小不能超过 " + (MAX_TOTAL_IMAGE_BYTES / 1024 / 1024) + "MB");
            }
            String name = map.get("name") instanceof String value ? value.trim() : "";
            if (name.length() > 160) name = name.substring(0, 160);
            if (name.isBlank()) name = "image";
            attachments.add(new ChatAttachment(name, mimeType, "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(decoded)));
        }
        return List.copyOf(attachments);
    }

    private ChatMessage message(ResultSet rows) throws SQLException {
        String usageJson = rows.getString("usage_json");
        Object usage = null;
        if (usageJson != null && !usageJson.isBlank()) {
            try {
                usage = mapper.readTree(usageJson);
            } catch (Exception ignored) {
                usage = null;
            }
        }
        List<ChatAttachment> attachments = new ArrayList<>();
        String attachmentsJson = rows.getString("attachments_json");
        if (attachmentsJson != null && !attachmentsJson.isBlank()) {
            try {
                JsonNode root = mapper.readTree(attachmentsJson);
                if (root.isArray()) {
                    for (JsonNode item : root) {
                        attachments.add(new ChatAttachment(item.path("name").asText("image"),
                                item.path("mimeType").asText("image/png"), item.path("dataUrl").asText("")));
                    }
                }
            } catch (Exception ignored) {
                attachments.clear();
            }
        }
        long durationValue = rows.getLong("duration_ms");
        Long duration = rows.wasNull() ? null : durationValue;
        return new ChatMessage(
                rows.getString("id"),
                rows.getString("conversation_id"),
                rows.getString("user_id"),
                rows.getString("role"),
                rows.getString("content"),
                rows.getString("reasoning"),
                rows.getString("status"),
                rows.getString("created_at"),
                rows.getString("model"),
                rows.getString("provider_id"),
                rows.getString("call_id"),
                duration,
                usage,
                rows.getString("error"),
                rows.getString("error_code"),
                List.copyOf(attachments),
                rows.getInt("sort_order"));
    }

    private ChatConversationSummary summary(ResultSet rows) throws SQLException {
        String preview = rows.getString("last_preview");
        String compact = preview == null ? "" : preview.replaceAll("\\s+", " ").trim();
        if (compact.isEmpty()) compact = "（空消息）";
        if (compact.length() > 120) compact = compact.substring(0, 120) + "…";
        return new ChatConversationSummary(
                rows.getString("id"),
                rows.getString("user_id"),
                rows.getString("title"),
                rows.getString("created_at"),
                rows.getString("updated_at"),
                rows.getInt("message_count"),
                compact);
    }

    private static boolean isDefaultTitle(String title) {
        return title == null || title.isBlank() || "新对话".equals(title);
    }

    private static String titleFrom(String text, List<ChatAttachment> attachments) {
        if (text == null || text.isBlank()) return attachments.isEmpty() ? "新对话" : "图片对话";
        return normalizeTitle(text, "新对话");
    }

    private static String normalizeTitle(String value, String fallback) {
        String compact = value == null ? "" : value.replaceAll("\\s+", " ").trim();
        if (compact.isEmpty()) return fallback;
        if (compact.length() > MAX_TITLE) {
            int end = compact.offsetByCodePoints(0, MAX_TITLE);
            return compact.substring(0, end) + "…";
        }
        return compact;
    }

    private static String requiredText(Object raw, int maxLength, String message) {
        if (!(raw instanceof String value) || value.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_TURN_INVALID", message);
        }
        String result = value.trim();
        if (result.length() > maxLength) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_TURN_INVALID", message + "（过长）");
        }
        return result;
    }

    private static String nullableText(Object value, int maxLength, String field) {
        if (value == null) return null;
        if (!(value instanceof String text)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_PATCH_INVALID", field + "必须为字符串或null");
        }
        if (text.length() > maxLength) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_PATCH_INVALID", field + "过长");
        }
        return text;
    }

    private static Long nullableDuration(Object value) {
        if (value == null) return null;
        if (!(value instanceof Number number)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_PATCH_INVALID", "durationMs必须为非负整数或null");
        }
        double raw = number.doubleValue();
        long duration = number.longValue();
        if (!Double.isFinite(raw) || raw != Math.rint(raw) || duration < 0 || duration > 86_400_000L) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_PATCH_INVALID", "durationMs必须为非负整数或null");
        }
        return duration;
    }

    private static String patchTargetText(Object value, int maxLength, String field) {
        if (!(value instanceof String text) || text.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_PATCH_INVALID", field + "必须为非空字符串");
        }
        String trimmed = text.trim();
        if (trimmed.length() > maxLength) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_MESSAGE_PATCH_INVALID", field + "过长");
        }
        return trimmed;
    }

    private static void requireUser(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "请先登录");
        }
    }

    private static ApiException conversationNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "CHAT_CONVERSATION_NOT_FOUND", "聊天会话不存在");
    }

    private static ApiException messageNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "CHAT_MESSAGE_NOT_FOUND", "聊天消息不存在");
    }

    private static ApiException storeFailure(Exception exception) {
        return new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "CHAT_STORE_FAILED",
                "聊天历史存储失败: " + exception.getMessage());
    }

    private void rollback() {
        try {
            if (connection != null) connection.rollback();
        } catch (SQLException ignored) {
        }
    }

    private void restoreAutoCommit() {
        try {
            if (connection != null) connection.setAutoCommit(true);
        } catch (SQLException ignored) {
        }
    }
}
