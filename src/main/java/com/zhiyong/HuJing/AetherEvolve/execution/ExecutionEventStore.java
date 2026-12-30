package com.zhiyong.HuJing.AetherEvolve.execution;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import tools.jackson.databind.ObjectMapper;

/**
 * Append-only execution fact store. It lives in the shared local state.sqlite as additive schema version 3.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Component
public class ExecutionEventStore {
    private static final Logger log = LoggerFactory.getLogger(ExecutionEventStore.class);
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;
    private Connection connection;

    public ExecutionEventStore(WorkRoot workRoot, ObjectMapper mapper) {
        this.workRoot = workRoot;
        this.mapper = mapper;
    }

    public record AppendResult(String eventId, boolean inserted, long localSeq, long recordedAtMs) {
    }

    public record Stats(long eventCount, long latestLocalSeq, List<Integer> schemaVersions) {
    }

    public Path databasePath() {
        return workRoot.path().resolve(".aether/state.sqlite");
    }

    @PostConstruct
    public synchronized void init() {
        try {
            Files.createDirectories(workRoot.path().resolve(".aether"));
            connection = DriverManager.getConnection("jdbc:sqlite:" + databasePath());
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA synchronous=NORMAL");
                statement.execute("PRAGMA busy_timeout=5000");
                statement.execute("PRAGMA foreign_keys=ON");
                statement.execute("CREATE TABLE IF NOT EXISTS schema_migrations(version INTEGER PRIMARY KEY, applied_at TEXT NOT NULL)");
                statement.execute("INSERT OR IGNORE INTO schema_migrations(version,applied_at) VALUES(3,'" + Instant.now() + "')");
                statement.execute("CREATE TABLE IF NOT EXISTS execution_events("
                        + "local_seq INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "schema_version INTEGER NOT NULL,"
                        + "event_id TEXT NOT NULL UNIQUE,"
                        + "type TEXT NOT NULL,"
                        + "occurred_at_ms INTEGER NOT NULL,"
                        + "recorded_at_ms INTEGER NOT NULL,"
                        + "source TEXT NOT NULL,"
                        + "actor TEXT,"
                        + "session_id TEXT,"
                        + "task_id TEXT,"
                        + "plan_id TEXT,"
                        + "plan_revision INTEGER,"
                        + "node_id TEXT,"
                        + "attempt_id TEXT,"
                        + "call_id TEXT,"
                        + "tool_call_id TEXT,"
                        + "correlation_id TEXT,"
                        + "causation_id TEXT,"
                        + "status TEXT,"
                        + "payload_json TEXT NOT NULL,"
                        + "payload_ref TEXT,"
                        + "payload_sha256 TEXT NOT NULL,"
                        + "payload_bytes INTEGER NOT NULL"
                        + ")");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_execution_task ON execution_events(task_id, local_seq)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_execution_session ON execution_events(session_id, local_seq)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_execution_type ON execution_events(type, local_seq)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_execution_correlation ON execution_events(correlation_id, local_seq)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_execution_tool_call ON execution_events(tool_call_id)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_execution_call ON execution_events(call_id)");
            }
            log.info("execution.event.store.ready path={} schema=3", databasePath());
        } catch (Exception exception) {
            throw new IllegalStateException("无法初始化执行事件库: " + exception.getMessage(), exception);
        }
    }

    @PreDestroy
    public synchronized void close() {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (Exception exception) {
            log.warn("execution.event.store.close.failed reason={}", exception.toString());
        } finally {
            connection = null;
        }
    }

    public synchronized AppendResult append(ExecutionEventDraft draft) {
        ensureOpen();
        if (draft == null) {
            throw new IllegalArgumentException("execution event draft is null");
        }
        try {
            byte[] payloadBytes = mapper.writeValueAsBytes(draft.payload());
            String payloadJson = new String(payloadBytes, StandardCharsets.UTF_8);
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payloadBytes));
            long recordedAtMs = System.currentTimeMillis();
            String sql = "INSERT OR IGNORE INTO execution_events("
                    + "schema_version,event_id,type,occurred_at_ms,recorded_at_ms,source,actor,"
                    + "session_id,task_id,plan_id,plan_revision,node_id,attempt_id,call_id,tool_call_id,"
                    + "correlation_id,causation_id,status,payload_json,payload_ref,payload_sha256,payload_bytes"
                    + ") VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
            try (PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                int i = 1;
                statement.setInt(i++, ExecutionEventDraft.SCHEMA_VERSION);
                statement.setString(i++, draft.eventId());
                statement.setString(i++, draft.type());
                statement.setLong(i++, draft.occurredAtMs());
                statement.setLong(i++, recordedAtMs);
                statement.setString(i++, draft.source());
                statement.setString(i++, draft.actor());
                statement.setString(i++, draft.sessionId());
                statement.setString(i++, draft.taskId());
                statement.setString(i++, draft.planId());
                setInteger(statement, i++, draft.planRevision());
                statement.setString(i++, draft.nodeId());
                statement.setString(i++, draft.attemptId());
                statement.setString(i++, draft.callId());
                statement.setString(i++, draft.toolCallId());
                statement.setString(i++, draft.correlationId());
                statement.setString(i++, draft.causationId());
                statement.setString(i++, draft.status());
                statement.setString(i++, payloadJson);
                statement.setString(i++, draft.payloadRef());
                statement.setString(i++, digest);
                statement.setLong(i, payloadBytes.length);
                int inserted = statement.executeUpdate();
                if (inserted > 0) {
                    long localSeq = -1L;
                    try (ResultSet keys = statement.getGeneratedKeys()) {
                        if (keys.next()) {
                            localSeq = keys.getLong(1);
                        }
                    }
                    if (localSeq < 0) {
                        localSeq = findLocalSeq(draft.eventId());
                    }
                    log.debug("execution.event.appended localSeq={} eventId={} type={}", localSeq, draft.eventId(), draft.type());
                    return new AppendResult(draft.eventId(), true, localSeq, recordedAtMs);
                }
                Existing existing = findExisting(draft.eventId());
                if (existing == null) {
                    throw new IllegalStateException("execution event was ignored but not found: " + draft.eventId());
                }
                return new AppendResult(draft.eventId(), false, existing.localSeq, existing.recordedAtMs);
            }
        } catch (Exception exception) {
            throw new IllegalStateException("写入执行事件失败: " + exception.getMessage(), exception);
        }
    }

    public synchronized List<ExecutionEvent> query(String taskId, String sessionId, String callId, String toolCallId,
                                                    String type, long afterLocalSeq, int limit) {
        return query(taskId, sessionId, callId, toolCallId, type, afterLocalSeq, limit, false);
    }

    /**
     * Read events ordered by localSeq. Ascending treats the boundary as an
     * exclusive lower bound (classic "after" cursor); descending treats it as
     * an exclusive upper bound ("before" cursor) so newest-first paging works
     * without changing stored facts.
     */
    public synchronized List<ExecutionEvent> query(String taskId, String sessionId, String callId, String toolCallId,
                                                    String type, long boundaryLocalSeq, int limit, boolean descending) {
        ensureOpen();
        if (limit < 1) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder("SELECT local_seq,schema_version,event_id,type,occurred_at_ms,recorded_at_ms,source,actor,"
                + "session_id,task_id,plan_id,plan_revision,node_id,attempt_id,call_id,tool_call_id,"
                + "correlation_id,causation_id,status,payload_json,payload_ref,payload_sha256,payload_bytes "
                + "FROM execution_events WHERE local_seq " + (descending ? "<" : ">") + " ?");
        List<String> values = new ArrayList<>();
        addFilter(sql, values, "task_id", taskId);
        addFilter(sql, values, "session_id", sessionId);
        addFilter(sql, values, "call_id", callId);
        addFilter(sql, values, "tool_call_id", toolCallId);
        addFilter(sql, values, "type", type);
        sql.append(descending ? " ORDER BY local_seq DESC LIMIT ?" : " ORDER BY local_seq ASC LIMIT ?");
        List<ExecutionEvent> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            int i = 1;
            statement.setLong(i++, boundaryLocalSeq);
            for (String value : values) {
                statement.setString(i++, value);
            }
            statement.setInt(i, limit);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(readRow(rows));
                }
            }
        } catch (Exception exception) {
            throw new IllegalStateException("读取执行事件失败: " + exception.getMessage(), exception);
        }
        return result;
    }

    public synchronized Stats stats() {
        ensureOpen();
        try (Statement statement = connection.createStatement()) {
            long count;
            long latest;
            try (ResultSet rows = statement.executeQuery("SELECT COUNT(*),COALESCE(MAX(local_seq),0) FROM execution_events")) {
                rows.next();
                count = rows.getLong(1);
                latest = rows.getLong(2);
            }
            List<Integer> versions = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery("SELECT version FROM schema_migrations ORDER BY version")) {
                while (rows.next()) {
                    versions.add(rows.getInt(1));
                }
            }
            return new Stats(count, latest, List.copyOf(versions));
        } catch (Exception exception) {
            throw new IllegalStateException("读取执行事件统计失败: " + exception.getMessage(), exception);
        }
    }

    private ExecutionEvent readRow(ResultSet rows) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = mapper.readValue(rows.getString("payload_json"), Map.class);
        return new ExecutionEvent(
                rows.getInt("schema_version"),
                rows.getString("event_id"),
                rows.getLong("local_seq"),
                rows.getString("type"),
                rows.getLong("occurred_at_ms"),
                rows.getLong("recorded_at_ms"),
                rows.getString("source"),
                rows.getString("actor"),
                rows.getString("session_id"),
                rows.getString("task_id"),
                rows.getString("plan_id"),
                nullableInteger(rows, "plan_revision"),
                rows.getString("node_id"),
                rows.getString("attempt_id"),
                rows.getString("call_id"),
                rows.getString("tool_call_id"),
                rows.getString("correlation_id"),
                rows.getString("causation_id"),
                rows.getString("status"),
                payload,
                rows.getString("payload_ref"),
                rows.getString("payload_sha256"),
                nullableLong(rows, "payload_bytes"));
    }

    private void addFilter(StringBuilder sql, List<String> values, String column, String value) {
        if (value != null && !value.isBlank()) {
            sql.append(" AND ").append(column).append(" = ?");
            values.add(value.trim());
        }
    }

    private long findLocalSeq(String eventId) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("SELECT local_seq FROM execution_events WHERE event_id=?")) {
            statement.setString(1, eventId);
            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) {
                    return rows.getLong(1);
                }
            }
        }
        return -1L;
    }

    private Existing findExisting(String eventId) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("SELECT local_seq,recorded_at_ms FROM execution_events WHERE event_id=?")) {
            statement.setString(1, eventId);
            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) {
                    return new Existing(rows.getLong(1), rows.getLong(2));
                }
            }
        }
        return null;
    }

    private static void setInteger(PreparedStatement statement, int index, Integer value) throws Exception {
        if (value == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setInt(index, value);
        }
    }

    private static Integer nullableInteger(ResultSet rows, String column) throws Exception {
        int value = rows.getInt(column);
        return rows.wasNull() ? null : value;
    }

    private static Long nullableLong(ResultSet rows, String column) throws Exception {
        long value = rows.getLong(column);
        return rows.wasNull() ? null : value;
    }

    private void ensureOpen() {
        if (connection == null) {
            throw new IllegalStateException("执行事件库尚未初始化或已关闭");
        }
    }

    private record Existing(long localSeq, long recordedAtMs) {
    }
}
