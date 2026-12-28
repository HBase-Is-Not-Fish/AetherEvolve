package com.zhiyong.HuJing.AetherEvolve.ledger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import com.zhiyong.HuJing.AetherEvolve.pricing.PricingOutcome;

/**
 * Persistent SQLite token ledger. The database is the source of truth; aggregation is computed per request.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Component
public class TokenLedgerStore {
    private static final Logger log = LoggerFactory.getLogger(TokenLedgerStore.class);
    private final WorkRoot workRoot;
    private Connection connection;

    public TokenLedgerStore(WorkRoot workRoot) {
        this.workRoot = workRoot;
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
                statement.execute("CREATE TABLE IF NOT EXISTS token_usage("
                        + "call_id TEXT PRIMARY KEY,"
                        + "occurred_at_ms INTEGER NOT NULL,"
                        + "ended_at_ms INTEGER,"
                        + "duration_ms INTEGER,"
                        + "provider_id TEXT NOT NULL,"
                        + "provider_source TEXT NOT NULL,"
                        + "model TEXT NOT NULL,"
                        + "feature TEXT,"
                        + "task_id TEXT,"
                        + "session_id TEXT,"
                        + "caller TEXT,"
                        + "stream INTEGER NOT NULL DEFAULT 0,"
                        + "status TEXT NOT NULL,"
                        + "error_code TEXT,"
                        + "prompt_tokens INTEGER,"
                        + "completion_tokens INTEGER,"
                        + "total_tokens INTEGER,"
                        + "cached_prompt_tokens INTEGER,"
                        + "reasoning_tokens INTEGER,"
                        + "currency TEXT,"
                        + "prompt_cost REAL,"
                        + "completion_cost REAL,"
                        + "total_cost REAL,"
                        + "pricing_policy TEXT,"
                        + "pricing_status TEXT,"
                        + "pricing_fallback INTEGER NOT NULL DEFAULT 0,"
                        + "pricing_note TEXT,"
                        + "record_origin TEXT NOT NULL DEFAULT 'live'"
                        + ")");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_token_usage_occurred ON token_usage(occurred_at_ms)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_token_usage_model ON token_usage(provider_id, model, occurred_at_ms)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_token_usage_task ON token_usage(task_id, occurred_at_ms)");
                statement.execute("INSERT OR IGNORE INTO schema_migrations(version, applied_at) VALUES(2,'" + Instant.now() + "')");
            }
            log.info("token.ledger.ready path={} schema=2", databasePath());
        } catch (Exception exception) {
            throw new IllegalStateException("无法初始化Token账本: " + exception.getMessage(), exception);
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
            log.warn("token.ledger.close.failed reason={}", exception.toString());
        } finally {
            connection = null;
        }
    }

    /**
     * Inserts a terminal model call. Returns false when the callId was already recorded.
     */
    public synchronized boolean record(TokenUsageRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("token usage record is null");
        }
        ensureOpen();
        String sql = "INSERT OR IGNORE INTO token_usage("
                + "call_id,occurred_at_ms,ended_at_ms,duration_ms,provider_id,provider_source,model,feature,task_id,session_id,caller,stream,status,error_code,"
                + "prompt_tokens,completion_tokens,total_tokens,cached_prompt_tokens,reasoning_tokens,"
                + "currency,prompt_cost,completion_cost,total_cost,pricing_policy,pricing_status,pricing_fallback,pricing_note,record_origin"
                + ") VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            int i = 1;
            statement.setString(i++, record.callId());
            statement.setLong(i++, record.occurredAtMs());
            setLong(statement, i++, record.endedAtMs());
            setLong(statement, i++, record.durationMs());
            statement.setString(i++, record.providerId());
            statement.setString(i++, record.providerSource());
            statement.setString(i++, record.model());
            statement.setString(i++, record.feature());
            statement.setString(i++, record.taskId());
            statement.setString(i++, record.sessionId());
            statement.setString(i++, record.caller());
            statement.setInt(i++, record.stream() ? 1 : 0);
            statement.setString(i++, record.status());
            statement.setString(i++, record.errorCode());
            setLong(statement, i++, record.promptTokens());
            setLong(statement, i++, record.completionTokens());
            setLong(statement, i++, record.totalTokens());
            setLong(statement, i++, record.cachedPromptTokens());
            setLong(statement, i++, record.reasoningTokens());
            PricingOutcome pricing = record.pricing();
            statement.setString(i++, pricing.currency());
            setDouble(statement, i++, pricing.promptCost());
            setDouble(statement, i++, pricing.completionCost());
            setDouble(statement, i++, pricing.totalCost());
            statement.setString(i++, pricing.policy());
            statement.setString(i++, pricing.status());
            statement.setInt(i++, pricing.fallback() ? 1 : 0);
            statement.setString(i++, pricing.note());
            statement.setString(i, record.recordOrigin());
            int inserted = statement.executeUpdate();
            if (inserted > 0) {
                log.info("token.ledger.recorded callId={} provider={} model={} status={} pricing={}",
                        record.callId(), record.providerId(), record.model(), record.status(), pricing.status());
            } else {
                log.debug("token.ledger.duplicate callId={}", record.callId());
            }
            return inserted > 0;
        } catch (Exception exception) {
            throw new IllegalStateException("写入Token账本失败: " + exception.getMessage(), exception);
        }
    }

    public synchronized List<TokenUsageRecord> query(long fromMs, long toMs, TokenFilter filter) {
        ensureOpen();
        StringBuilder sql = new StringBuilder("SELECT call_id,occurred_at_ms,ended_at_ms,duration_ms,provider_id,provider_source,model,feature,task_id,session_id,caller,stream,status,error_code,"
                + "prompt_tokens,completion_tokens,total_tokens,cached_prompt_tokens,reasoning_tokens,"
                + "currency,prompt_cost,completion_cost,total_cost,pricing_policy,pricing_status,pricing_fallback,pricing_note,record_origin "
                + "FROM token_usage WHERE occurred_at_ms >= ? AND occurred_at_ms < ?");
        List<String> values = new ArrayList<>();
        if (filter != null) {
            addFilter(sql, values, "provider_id", filter.providerId());
            addFilter(sql, values, "model", filter.model());
            addFilter(sql, values, "task_id", filter.taskId());
            addFilter(sql, values, "session_id", filter.sessionId());
            addFilter(sql, values, "feature", filter.feature());
            addFilter(sql, values, "caller", filter.caller());
        }
        sql.append(" ORDER BY occurred_at_ms ASC, call_id ASC");
        List<TokenUsageRecord> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            int i = 1;
            statement.setLong(i++, fromMs);
            statement.setLong(i++, toMs);
            for (String value : values) {
                statement.setString(i++, value);
            }
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(readRow(rows));
                }
            }
        } catch (Exception exception) {
            throw new IllegalStateException("读取Token账本失败: " + exception.getMessage(), exception);
        }
        return result;
    }

    public synchronized boolean hasAny() {
        ensureOpen();
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT 1 FROM token_usage LIMIT 1")) {
            return rows.next();
        } catch (Exception exception) {
            throw new IllegalStateException("检查Token账本失败: " + exception.getMessage(), exception);
        }
    }

    public synchronized long count() {
        ensureOpen();
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM token_usage")) {
            return rows.next() ? rows.getLong(1) : 0L;
        } catch (Exception exception) {
            throw new IllegalStateException("统计Token账本失败: " + exception.getMessage(), exception);
        }
    }

    private void addFilter(StringBuilder sql, List<String> values, String column, String value) {
        if (value != null) {
            sql.append(" AND ").append(column).append(" = ?");
            values.add(value);
        }
    }

    private TokenUsageRecord readRow(ResultSet rows) throws Exception {
        PricingOutcome pricing = new PricingOutcome(
                rows.getString("pricing_status"),
                rows.getString("pricing_policy"),
                rows.getString("currency"),
                nullableDouble(rows, "prompt_cost"),
                nullableDouble(rows, "completion_cost"),
                nullableDouble(rows, "total_cost"),
                rows.getInt("pricing_fallback") != 0,
                rows.getString("pricing_note"));
        return new TokenUsageRecord(
                rows.getString("call_id"),
                rows.getLong("occurred_at_ms"),
                nullableLong(rows, "ended_at_ms"),
                nullableLong(rows, "duration_ms"),
                rows.getString("provider_id"),
                rows.getString("provider_source"),
                rows.getString("model"),
                rows.getString("feature"),
                rows.getString("task_id"),
                rows.getString("session_id"),
                rows.getString("caller"),
                rows.getInt("stream") != 0,
                rows.getString("status"),
                rows.getString("error_code"),
                nullableLong(rows, "prompt_tokens"),
                nullableLong(rows, "completion_tokens"),
                nullableLong(rows, "total_tokens"),
                nullableLong(rows, "cached_prompt_tokens"),
                nullableLong(rows, "reasoning_tokens"),
                pricing,
                rows.getString("record_origin"));
    }

    private static Long nullableLong(ResultSet rows, String column) throws Exception {
        long value = rows.getLong(column);
        return rows.wasNull() ? null : value;
    }

    private static Double nullableDouble(ResultSet rows, String column) throws Exception {
        double value = rows.getDouble(column);
        return rows.wasNull() ? null : value;
    }

    private static void setLong(PreparedStatement statement, int index, Long value) throws Exception {
        if (value == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setLong(index, value);
        }
    }

    private static void setDouble(PreparedStatement statement, int index, Double value) throws Exception {
        if (value == null) {
            statement.setNull(index, Types.REAL);
        } else {
            statement.setDouble(index, value);
        }
    }

    private void ensureOpen() {
        if (connection == null) {
            throw new IllegalStateException("Token账本尚未初始化或已关闭");
        }
    }
}
