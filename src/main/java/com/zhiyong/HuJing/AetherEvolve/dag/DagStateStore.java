package com.zhiyong.HuJing.AetherEvolve.dag;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import tools.jackson.databind.ObjectMapper;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@Component
public class DagStateStore {
    private static final Logger log = LoggerFactory.getLogger(DagStateStore.class);
    private static final java.util.Set<String> TERMINAL_STATUSES = java.util.Set.of("succeeded", "failed", "canceled", "blocked");
    private static final int CHECKPOINT_RETENTION = 50;
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;
    private Connection connection;

    public DagStateStore(WorkRoot workRoot, ObjectMapper mapper) {
        this.workRoot = workRoot;
        this.mapper = mapper;
    }

    public record TaskRow(String taskId, String goal, String status, String planId, int revision, int maxParallelism,
                          String createdAt, String updatedAt, String completedAt, String errorJson) {
    }

    public record NodeRow(String planId, DagNodeSpec spec, String state, String attemptId, String resultJson,
                          String errorJson, String nextAttemptAt) {
    }

    public record AttemptRow(String attemptId, String taskId, String nodeId, String planId, int attemptNo,
                             String status, String startedAt, String endedAt, String errorJson, String resultJson) {
    }

    public record EventRow(long eventSeq, String eventId, String taskId, String type, String occurredAt, String payloadJson) {
    }

    public record CheckpointRow(long checkpointId, String taskId, long eventSeq, String stateJson, String createdAt) {
    }

    public record RetryResetResult(List<String> resetNodes, List<String> unsafeNodes, TaskRow task) {
    }

    @PostConstruct
    public synchronized void init() {
        try {
            Files.createDirectories(workRoot.path().resolve(".aether"));
            connection = DriverManager.getConnection("jdbc:sqlite:" + workRoot.path().resolve(".aether/state.sqlite"));
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA synchronous=NORMAL");
                statement.execute("PRAGMA busy_timeout=5000");
                statement.execute("PRAGMA foreign_keys=ON");
                statement.execute("CREATE TABLE IF NOT EXISTS schema_migrations(version INTEGER PRIMARY KEY, applied_at TEXT NOT NULL)");
                statement.execute("INSERT OR IGNORE INTO schema_migrations(version,applied_at) VALUES(1,'" + Instant.now() + "')");
                statement.execute("CREATE TABLE IF NOT EXISTS tasks(task_id TEXT PRIMARY KEY, goal TEXT NOT NULL, status TEXT NOT NULL, plan_id TEXT, revision INTEGER NOT NULL, max_parallelism INTEGER NOT NULL, created_at TEXT NOT NULL, updated_at TEXT NOT NULL, completed_at TEXT, error_json TEXT)");
                statement.execute("CREATE TABLE IF NOT EXISTS plans(plan_id TEXT PRIMARY KEY, task_id TEXT NOT NULL, revision INTEGER NOT NULL, parent_plan_id TEXT, reason TEXT, created_at TEXT NOT NULL, state TEXT NOT NULL)");
                statement.execute("CREATE TABLE IF NOT EXISTS nodes(plan_id TEXT NOT NULL, node_id TEXT NOT NULL, title TEXT, kind TEXT NOT NULL, spec_json TEXT NOT NULL, depends_on_json TEXT NOT NULL, PRIMARY KEY(plan_id,node_id))");
                statement.execute("CREATE TABLE IF NOT EXISTS node_states(task_id TEXT NOT NULL, node_id TEXT NOT NULL, status TEXT NOT NULL, attempt_id TEXT, result_json TEXT, updated_at TEXT NOT NULL, PRIMARY KEY(task_id,node_id))");
                statement.execute("CREATE TABLE IF NOT EXISTS attempts(attempt_id TEXT PRIMARY KEY, task_id TEXT NOT NULL, node_id TEXT NOT NULL, plan_id TEXT NOT NULL, attempt_no INTEGER NOT NULL, status TEXT NOT NULL, started_at TEXT NOT NULL, ended_at TEXT, error_json TEXT, result_json TEXT)");
                statement.execute("CREATE TABLE IF NOT EXISTS events(event_seq INTEGER PRIMARY KEY AUTOINCREMENT, event_id TEXT UNIQUE NOT NULL, task_id TEXT, type TEXT NOT NULL, occurred_at TEXT NOT NULL, payload_json TEXT)");
                statement.execute("CREATE TABLE IF NOT EXISTS checkpoints(checkpoint_id INTEGER PRIMARY KEY AUTOINCREMENT, task_id TEXT NOT NULL, event_seq INTEGER, state_json TEXT NOT NULL, created_at TEXT NOT NULL)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_attempts_task ON attempts(task_id, node_id)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_events_task ON events(task_id, event_seq)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_checkpoints_task ON checkpoints(task_id, checkpoint_id)");
            }
            ensureColumn("node_states", "next_attempt_at", "TEXT");
            ensureColumn("node_states", "error_json", "TEXT");
            try (Statement statement = connection.createStatement()) {
                statement.execute("INSERT OR IGNORE INTO schema_migrations(version,applied_at) VALUES(2,'" + Instant.now() + "')");
            }
            log.info("dag.state.ready path={} schema=2", workRoot.path().resolve(".aether/state.sqlite"));
        } catch (Exception exception) {
            throw new IllegalStateException("无法初始化DAG状态库: " + exception.getMessage(), exception);
        }
    }

    /** Idempotent additive migration for work roots created by older releases. */
    private void ensureColumn(String table, String column, String definition) throws Exception {
        Set<String> columns = new LinkedHashSet<>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rows.next()) {
                columns.add(rows.getString("name"));
            }
        }
        if (!columns.contains(column)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
            }
            log.info("dag.state.migrated table={} column={}", table, column);
        }
    }

    @PreDestroy
    public synchronized void close() {
        if (connection == null) {
            return;
        }
        try {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            }
            connection.close();
        } catch (Exception exception) {
            log.warn("dag.state.close.failed reason={}", exception.toString());
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T run() throws Exception;
    }

    private <T> T transaction(SqlWork<T> work) {
        try {
            connection.setAutoCommit(false);
            try {
                T value = work.run();
                connection.commit();
                return value;
            } catch (Exception exception) {
                connection.rollback();
                throw exception;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (RuntimeException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("DAG状态库操作失败: " + exception.getMessage(), exception);
        }
    }

    private static String now() {
        return Instant.now().toString();
    }

    private static String uuid(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    public synchronized TaskRow createTask(String taskId, String goal, List<DagNodeSpec> nodes, int maxParallelism) {
        String planId = uuid("plan");
        String timestamp = now();
        return transaction(() -> {
            try (PreparedStatement statement = connection.prepareStatement("INSERT INTO tasks(task_id,goal,status,plan_id,revision,max_parallelism,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?)")) {
                statement.setString(1, taskId);
                statement.setString(2, goal);
                statement.setString(3, "created");
                statement.setString(4, planId);
                statement.setInt(5, 1);
                statement.setInt(6, maxParallelism);
                statement.setString(7, timestamp);
                statement.setString(8, timestamp);
                statement.executeUpdate();
            }
            insertPlan(planId, taskId, 1, null, "initial", timestamp, "active");
            insertNodes(planId, nodes);
            insertInitialStates(taskId, nodes, timestamp);
            insertEvent(taskId, "task.created", "{\"goal\":" + mapper.writeValueAsString(goal) + ",\"revision\":1,\"nodes\":" + nodes.size() + "}");
            writeCheckpoint(taskId);
            return getTask(taskId);
        });
    }

    public synchronized boolean markRunning(String taskId) {
        return transaction(() -> {
            String timestamp = now();
            try (PreparedStatement statement = connection.prepareStatement("UPDATE tasks SET status='running', updated_at=? WHERE task_id=? AND status='created'")) {
                statement.setString(1, timestamp);
                statement.setString(2, taskId);
                if (statement.executeUpdate() == 0) {
                    return false;
                }
            }
            insertEvent(taskId, "task.started", "{}");
            writeCheckpoint(taskId);
            return true;
        });
    }

    private void insertPlan(String planId, String taskId, int revision, String parent, String reason, String timestamp, String state) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO plans(plan_id,task_id,revision,parent_plan_id,reason,created_at,state) VALUES(?,?,?,?,?,?,?)")) {
            statement.setString(1, planId);
            statement.setString(2, taskId);
            statement.setInt(3, revision);
            statement.setString(4, parent);
            statement.setString(5, reason);
            statement.setString(6, timestamp);
            statement.setString(7, state);
            statement.executeUpdate();
        }
    }

    private void insertNodes(String planId, List<DagNodeSpec> nodes) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO nodes(plan_id,node_id,title,kind,spec_json,depends_on_json) VALUES(?,?,?,?,?,?)")) {
            for (DagNodeSpec node : nodes) {
                statement.setString(1, planId);
                statement.setString(2, node.id());
                statement.setString(3, node.title());
                statement.setString(4, node.kind());
                statement.setString(5, mapper.writeValueAsString(node));
                statement.setString(6, mapper.writeValueAsString(node.dependsOn()));
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void insertInitialStates(String taskId, List<DagNodeSpec> nodes, String timestamp) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO node_states(task_id,node_id,status,updated_at) VALUES(?,?,?,?)")) {
            for (DagNodeSpec node : nodes) {
                statement.setString(1, taskId);
                statement.setString(2, node.id());
                statement.setString(3, "pending");
                statement.setString(4, timestamp);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void insertEvent(String taskId, String type, String payloadJson) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO events(event_id,task_id,type,occurred_at,payload_json) VALUES(?,?,?,?,?)")) {
            statement.setString(1, uuid("evt"));
            statement.setString(2, taskId);
            statement.setString(3, type);
            statement.setString(4, now());
            statement.setString(5, payloadJson);
            statement.executeUpdate();
        }
    }

    private void writeCheckpoint(String taskId) throws Exception {
        TaskRow task = getTask(taskId);
        List<Map<String, Object>> nodes = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("SELECT n.node_id,s.status,s.attempt_id,s.next_attempt_at,s.error_json FROM nodes n LEFT JOIN node_states s ON s.task_id=? AND s.node_id=n.node_id WHERE n.plan_id=? ORDER BY n.rowid")) {
            statement.setString(1, taskId);
            statement.setString(2, task.planId());
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    Map<String, Object> node = new LinkedHashMap<>();
                    node.put("nodeId", result.getString(1));
                    node.put("status", result.getString(2));
                    node.put("attemptId", result.getString(3));
                    node.put("nextAttemptAt", result.getString(4));
                    node.put("error", result.getString(5));
                    nodes.add(node);
                }
            }
        }
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("taskId", taskId);
        state.put("status", task.status());
        state.put("planId", task.planId());
        state.put("revision", task.revision());
        state.put("maxParallelism", task.maxParallelism());
        state.put("nodes", nodes);
        long eventSeq;
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery("SELECT COALESCE(MAX(event_seq),0) FROM events")) {
            result.next();
            eventSeq = result.getLong(1);
        }
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO checkpoints(task_id,event_seq,state_json,created_at) VALUES(?,?,?,?)")) {
            statement.setString(1, taskId);
            statement.setLong(2, eventSeq);
            statement.setString(3, mapper.writeValueAsString(state));
            statement.setString(4, now());
            statement.executeUpdate();
        }
        // Checkpoints are recovery/audit snapshots; keep history bounded so a
        // long-running task cannot grow the state database without limit.
        try (PreparedStatement prune = connection.prepareStatement(
                "DELETE FROM checkpoints WHERE task_id=? AND checkpoint_id NOT IN (SELECT checkpoint_id FROM checkpoints WHERE task_id=? ORDER BY checkpoint_id DESC LIMIT " + CHECKPOINT_RETENTION + ")")) {
            prune.setString(1, taskId);
            prune.setString(2, taskId);
            prune.executeUpdate();
        }
    }

    public synchronized List<CheckpointRow> checkpoints(String taskId, int limit) {
        int bounded = Math.max(1, Math.min(limit, 200));
        List<CheckpointRow> items = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT checkpoint_id,task_id,event_seq,state_json,created_at FROM checkpoints WHERE task_id=? ORDER BY checkpoint_id DESC LIMIT ?")) {
            statement.setString(1, taskId);
            statement.setInt(2, bounded);
            try (ResultSet row = statement.executeQuery()) {
                while (row.next()) {
                    items.add(new CheckpointRow(row.getLong(1), row.getString(2), row.getLong(3), row.getString(4), row.getString(5)));
                }
            }
            return items;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    public synchronized CheckpointRow latestCheckpoint(String taskId) {
        List<CheckpointRow> items = checkpoints(taskId, 1);
        return items.isEmpty() ? null : items.get(0);
    }

    public synchronized void recordRecoveryEvent(String taskId, String type, String payloadJson) {
        transaction(() -> {
            insertEvent(taskId, type, payloadJson);
            return null;
        });
    }

    public synchronized void rebuildCheckpoint(String taskId) {
        transaction(() -> {
            writeCheckpoint(taskId);
            return null;
        });
    }

    /**
     * Rebuild node state rows that are missing for the current plan from the
     * latest checkpoint snapshot. This is an additive repair only: existing
     * normalized rows are never overwritten by an older snapshot.
     */
    public synchronized List<String> repairMissingNodeStatesFromCheckpoint(String taskId) {
        return transaction(() -> {
            TaskRow task = getTask(taskId);
            if (task == null) {
                return List.of();
            }
            CheckpointRow checkpoint = latestCheckpoint(taskId);
            Map<String, String> snapshot = new LinkedHashMap<>();
            if (checkpoint != null) {
                var root = mapper.readTree(checkpoint.stateJson());
                if (taskId.equals(root.path("taskId").asText()) && task.planId().equals(root.path("planId").asText())) {
                    for (var node : root.path("nodes")) {
                        String nodeId = node.path("nodeId").asText(null);
                        String status = node.path("status").asText(null);
                        if (nodeId != null && status != null) {
                            snapshot.put(nodeId, status);
                        }
                    }
                }
            }
            List<String> missing = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT n.node_id FROM nodes n LEFT JOIN node_states s ON s.task_id=? AND s.node_id=n.node_id WHERE n.plan_id=? AND s.node_id IS NULL ORDER BY n.rowid")) {
                select.setString(1, taskId);
                select.setString(2, task.planId());
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        missing.add(rows.getString(1));
                    }
                }
            }
            if (missing.isEmpty()) {
                return List.of();
            }
            String timestamp = now();
            List<String> repaired = new ArrayList<>();
            for (String nodeId : missing) {
                String status = snapshot.getOrDefault(nodeId, "pending");
                if (!Set.of("pending", "running", "succeeded", "failed", "unknown", "canceled", "retry_wait", "blocked").contains(status)) {
                    status = "pending";
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO node_states(task_id,node_id,status,updated_at) VALUES(?,?,?,?)")) {
                    insert.setString(1, taskId);
                    insert.setString(2, nodeId);
                    insert.setString(3, status);
                    insert.setString(4, timestamp);
                    insert.executeUpdate();
                }
                repaired.add(nodeId);
                insertEvent(taskId, "node.recovered_from_checkpoint", mapper.writeValueAsString(Map.of(
                        "nodeId", nodeId, "status", status,
                        "checkpointId", checkpoint == null ? 0L : checkpoint.checkpointId())));
            }
            writeCheckpoint(taskId);
            return repaired;
        });
    }

    public synchronized TaskRow getTask(String taskId) {
        try (PreparedStatement statement = connection.prepareStatement("SELECT task_id,goal,status,plan_id,revision,max_parallelism,created_at,updated_at,completed_at,error_json FROM tasks WHERE task_id=?")) {
            statement.setString(1, taskId);
            try (ResultSet row = statement.executeQuery()) {
                if (!row.next()) {
                    return null;
                }
                return new TaskRow(row.getString(1), row.getString(2), row.getString(3), row.getString(4),
                        row.getInt(5), row.getInt(6), row.getString(7), row.getString(8), row.getString(9), row.getString(10));
            }
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    public synchronized List<TaskRow> listTasks() {
        List<TaskRow> tasks = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery("SELECT task_id FROM tasks ORDER BY created_at DESC")) {
            while (row.next()) {
                tasks.add(getTask(row.getString(1)));
            }
            return tasks;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    public synchronized List<TaskRow> recoverableTasks() {
        List<TaskRow> tasks = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery("SELECT task_id FROM tasks WHERE status IN ('created','running','canceling') ORDER BY created_at")) {
            while (row.next()) {
                tasks.add(getTask(row.getString(1)));
            }
            return tasks;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    public synchronized List<NodeRow> nodesForPlan(String taskId, String planId) {
        List<NodeRow> nodes = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("SELECT n.spec_json,s.status,s.attempt_id,s.result_json,s.error_json,s.next_attempt_at FROM nodes n LEFT JOIN node_states s ON s.task_id=? AND s.node_id=n.node_id WHERE n.plan_id=? ORDER BY n.rowid")) {
            statement.setString(1, taskId);
            statement.setString(2, planId);
            try (ResultSet row = statement.executeQuery()) {
                while (row.next()) {
                    DagNodeSpec spec = mapper.readValue(row.getString(1), DagNodeSpec.class);
                    nodes.add(new NodeRow(planId, spec, row.getString(2), row.getString(3), row.getString(4),
                            row.getString(5), row.getString(6)));
                }
            }
            return nodes;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    public synchronized boolean nodeIdEverUsed(String taskId, String nodeId) {
        try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM nodes n JOIN plans p ON p.plan_id=n.plan_id WHERE p.task_id=? AND n.node_id=?")) {
            statement.setString(1, taskId);
            statement.setString(2, nodeId);
            try (ResultSet row = statement.executeQuery()) {
                row.next();
                return row.getInt(1) > 0;
            }
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    public synchronized void startAttempt(String taskId, String planId, DagNodeSpec node, String attemptId, int attemptNo) {
        transaction(() -> {
            String timestamp = now();
            try (PreparedStatement statement = connection.prepareStatement("INSERT INTO attempts(attempt_id,task_id,node_id,plan_id,attempt_no,status,started_at) VALUES(?,?,?,?,?,?,?)")) {
                statement.setString(1, attemptId);
                statement.setString(2, taskId);
                statement.setString(3, node.id());
                statement.setString(4, planId);
                statement.setInt(5, attemptNo);
                statement.setString(6, "running");
                statement.setString(7, timestamp);
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("UPDATE node_states SET status='running',attempt_id=?,result_json=NULL,error_json=NULL,next_attempt_at=NULL,updated_at=? WHERE task_id=? AND node_id=?")) {
                statement.setString(1, attemptId);
                statement.setString(2, timestamp);
                statement.setString(3, taskId);
                statement.setString(4, node.id());
                statement.executeUpdate();
            }
            insertEvent(taskId, "node.started", mapper.writeValueAsString(Map.of("nodeId", node.id(), "attemptId", attemptId, "attemptNo", attemptNo, "planId", planId)));
            writeCheckpoint(taskId);
            return null;
        });
    }

    public synchronized void finishAttempt(String taskId, String nodeId, String attemptId, String attemptStatus, String nodeStatus,
                                           String resultJson, String errorJson, String payloadJson) {
        transaction(() -> {
            String timestamp = now();
            try (PreparedStatement statement = connection.prepareStatement("UPDATE attempts SET status=?,ended_at=?,result_json=?,error_json=? WHERE attempt_id=?")) {
                statement.setString(1, attemptStatus);
                statement.setString(2, timestamp);
                statement.setString(3, resultJson);
                statement.setString(4, errorJson);
                statement.setString(5, attemptId);
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("UPDATE node_states SET status=?,result_json=?,error_json=?,next_attempt_at=NULL,updated_at=? WHERE task_id=? AND node_id=?")) {
                statement.setString(1, nodeStatus);
                statement.setString(2, resultJson);
                statement.setString(3, errorJson);
                statement.setString(4, timestamp);
                statement.setString(5, taskId);
                statement.setString(6, nodeId);
                statement.executeUpdate();
            }
            insertEvent(taskId, "node." + nodeStatus, payloadJson);
            writeCheckpoint(taskId);
            return null;
        });
    }

    /**
     * Record a failed attempt that still has budget left and move the node to
     * retry_wait. The attempt row is final history; the node's own result is
     * cleared so a later attempt cannot be mistaken for the old one.
     */
    public synchronized void scheduleRetry(String taskId, String nodeId, String attemptId, String attemptStatus,
                                           String resultJson, String errorJson, String nextAttemptAt,
                                           int attemptNo, int maxAttempts, long delayMs) {
        transaction(() -> {
            String timestamp = now();
            try (PreparedStatement statement = connection.prepareStatement("UPDATE attempts SET status=?,ended_at=?,result_json=?,error_json=? WHERE attempt_id=?")) {
                statement.setString(1, attemptStatus);
                statement.setString(2, timestamp);
                statement.setString(3, resultJson);
                statement.setString(4, errorJson);
                statement.setString(5, attemptId);
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("UPDATE node_states SET status='retry_wait',attempt_id=NULL,result_json=NULL,error_json=?,next_attempt_at=?,updated_at=? WHERE task_id=? AND node_id=?")) {
                statement.setString(1, errorJson);
                statement.setString(2, nextAttemptAt);
                statement.setString(3, timestamp);
                statement.setString(4, taskId);
                statement.setString(5, nodeId);
                statement.executeUpdate();
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("nodeId", nodeId);
            payload.put("attemptId", attemptId);
            payload.put("attemptStatus", attemptStatus);
            payload.put("attemptNo", attemptNo);
            payload.put("maxAttempts", maxAttempts);
            payload.put("nextAttemptAt", nextAttemptAt);
            payload.put("delayMs", delayMs);
            insertEvent(taskId, "node.retry_scheduled", mapper.writeValueAsString(payload));
            writeCheckpoint(taskId);
            return null;
        });
    }

    /**
     * Reopen a terminal task and reset the selected subgraph to pending. The
     * caller has already validated safety/confirmation; this method keeps the
     * history (attempts and events) and only clears the current node view.
     */
    public synchronized RetryResetResult resetNodesForRetry(String taskId, List<String> nodeIds, List<String> unsafeNodes,
                                                            String reason, String requestedBy) {
        return transaction(() -> {
            String timestamp = now();
            try (PreparedStatement update = connection.prepareStatement("UPDATE tasks SET status='running',updated_at=?,completed_at=NULL,error_json=NULL WHERE task_id=?")) {
                update.setString(1, timestamp);
                update.setString(2, taskId);
                update.executeUpdate();
            }
            for (String nodeId : nodeIds) {
                try (PreparedStatement update = connection.prepareStatement("UPDATE node_states SET status='pending',attempt_id=NULL,result_json=NULL,error_json=NULL,next_attempt_at=NULL,updated_at=? WHERE task_id=? AND node_id=?")) {
                    update.setString(1, timestamp);
                    update.setString(2, taskId);
                    update.setString(3, nodeId);
                    update.executeUpdate();
                }
                Map<String, Object> nodePayload = new LinkedHashMap<>();
                nodePayload.put("nodeId", nodeId);
                nodePayload.put("reason", reason == null || reason.isBlank() ? "manual retry" : reason);
                nodePayload.put("requestedBy", requestedBy);
                insertEvent(taskId, "node.retry_requested", mapper.writeValueAsString(nodePayload));
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("reason", reason == null || reason.isBlank() ? "manual retry" : reason);
            payload.put("requestedBy", requestedBy);
            payload.put("resetNodes", nodeIds);
            payload.put("unsafeNodes", unsafeNodes);
            insertEvent(taskId, "task.retry_requested", mapper.writeValueAsString(payload));
            writeCheckpoint(taskId);
            return new RetryResetResult(List.copyOf(nodeIds), List.copyOf(unsafeNodes), getTask(taskId));
        });
    }

    /**
     * Mark an active task as canceling and stop its unstarted work. Running
     * attempts are left to the executor threads: they must publish their own
     * terminal fact (canceled, succeeded, or unknown for interrupted side
     * effects) before the task can become terminal "canceled".
     */
    public synchronized TaskRow requestCancel(String taskId, String reason) {
        return transaction(() -> {
            TaskRow task = getTask(taskId);
            if (task == null) {
                throw new IllegalStateException("task not found: " + taskId);
            }
            if (TERMINAL_STATUSES.contains(task.status())) {
                return task;
            }
            String timestamp = now();
            List<String> canceledNodes = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT node_id FROM node_states WHERE task_id=? AND status IN ('pending','retry_wait')")) {
                select.setString(1, taskId);
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        canceledNodes.add(rows.getString(1));
                    }
                }
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE node_states SET status='canceled',attempt_id=NULL,result_json=NULL,error_json=NULL,next_attempt_at=NULL,updated_at=? WHERE task_id=? AND status IN ('pending','retry_wait')")) {
                update.setString(1, timestamp);
                update.setString(2, taskId);
                update.executeUpdate();
            }
            for (String nodeId : canceledNodes) {
                insertEvent(taskId, "node.canceled", mapper.writeValueAsString(Map.of(
                        "nodeId", nodeId, "reason", reason == null || reason.isBlank() ? "task cancel requested" : reason,
                        "phase", "cancel_requested")));
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE tasks SET status='canceling',updated_at=? WHERE task_id=? AND status IN ('created','running','canceling')")) {
                update.setString(1, timestamp);
                update.setString(2, taskId);
                update.executeUpdate();
            }
            insertEvent(taskId, "task.cancel_requested", mapper.writeValueAsString(Map.of(
                    "reason", reason == null || reason.isBlank() ? "task cancel requested" : reason,
                    "canceledQueuedNodes", canceledNodes)));
            writeCheckpoint(taskId);
            return getTask(taskId);
        });
    }

    public synchronized List<String> markInterruptedAttemptsUnknown(String taskId) {
        return transaction(() -> {
            String timestamp = now();
            List<String> nodeIds = new ArrayList<>();
            String error = "{\"code\":\"PROCESS_RESTARTED\",\"message\":\"attempt was running when the JVM stopped; result is unknown\",\"retryable\":false}";
            try (PreparedStatement statement = connection.prepareStatement("SELECT attempt_id,node_id FROM attempts WHERE task_id=? AND status='running'")) {
                statement.setString(1, taskId);
                try (ResultSet row = statement.executeQuery()) {
                    while (row.next()) {
                        try (PreparedStatement update = connection.prepareStatement("UPDATE attempts SET status='unknown',ended_at=?,error_json=?,result_json=NULL WHERE attempt_id=?")) {
                            update.setString(1, timestamp);
                            update.setString(2, error);
                            update.setString(3, row.getString(1));
                            update.executeUpdate();
                        }
                        nodeIds.add(row.getString(2));
                    }
                }
            }
            for (String nodeId : nodeIds) {
                try (PreparedStatement update = connection.prepareStatement("UPDATE node_states SET status='unknown',result_json=?,error_json=?,next_attempt_at=NULL,updated_at=? WHERE task_id=? AND node_id=? AND status='running'")) {
                    update.setString(1, error);
                    update.setString(2, error);
                    update.setString(3, timestamp);
                    update.setString(4, taskId);
                    update.setString(5, nodeId);
                    update.executeUpdate();
                }
                insertEvent(taskId, "attempt.recovered.unknown", mapper.writeValueAsString(Map.of("nodeId", nodeId, "reason", "PROCESS_RESTARTED")));
            }
            writeCheckpoint(taskId);
            return nodeIds;
        });
    }

    public synchronized void resetNodePendingAfterRecovery(String taskId, String nodeId) {
        transaction(() -> {
            String timestamp = now();
            try (PreparedStatement statement = connection.prepareStatement("UPDATE node_states SET status='pending',attempt_id=NULL,result_json=NULL,error_json=NULL,next_attempt_at=NULL,updated_at=? WHERE task_id=? AND node_id=? AND status='unknown'")) {
                statement.setString(1, timestamp);
                statement.setString(2, taskId);
                statement.setString(3, nodeId);
                statement.executeUpdate();
            }
            insertEvent(taskId, "node.recovery.retry_safe", mapper.writeValueAsString(Map.of("nodeId", nodeId, "reason", "read_or_ensure_is_safe_to_retry")));
            writeCheckpoint(taskId);
            return null;
        });
    }

    public synchronized void finishTask(String taskId, String status, String errorJson) {
        transaction(() -> {
            String timestamp = now();
            try (PreparedStatement statement = connection.prepareStatement("UPDATE tasks SET status=?,updated_at=?,completed_at=?,error_json=? WHERE task_id=?")) {
                statement.setString(1, status);
                statement.setString(2, timestamp);
                statement.setString(3, timestamp);
                statement.setString(4, errorJson);
                statement.setString(5, taskId);
                statement.executeUpdate();
            }
            insertEvent(taskId, "task." + status, errorJson == null ? "{}" : errorJson);
            writeCheckpoint(taskId);
            return null;
        });
    }

    public synchronized TaskRow revisePlan(String taskId, String newPlanId, int newRevision, String reason,
                                           List<DagNodeSpec> newNodes, List<String> addedIds, List<String> removedIds) {
        return transaction(() -> {
            TaskRow task = getTask(taskId);
            String timestamp = now();
            try (PreparedStatement statement = connection.prepareStatement("UPDATE plans SET state='superseded' WHERE plan_id=?")) {
                statement.setString(1, task.planId());
                statement.executeUpdate();
            }
            insertPlan(newPlanId, taskId, newRevision, task.planId(), reason, timestamp, "active");
            insertNodes(newPlanId, newNodes);
            for (String id : removedIds) {
                try (PreparedStatement statement = connection.prepareStatement("DELETE FROM node_states WHERE task_id=? AND node_id=?")) {
                    statement.setString(1, taskId);
                    statement.setString(2, id);
                    statement.executeUpdate();
                }
            }
            for (String id : addedIds) {
                try (PreparedStatement statement = connection.prepareStatement("INSERT INTO node_states(task_id,node_id,status,updated_at) VALUES(?,?,'pending',?)")) {
                    statement.setString(1, taskId);
                    statement.setString(2, id);
                    statement.setString(3, timestamp);
                    statement.executeUpdate();
                }
            }
            try (PreparedStatement statement = connection.prepareStatement("UPDATE tasks SET plan_id=?,revision=?,updated_at=? WHERE task_id=?")) {
                statement.setString(1, newPlanId);
                statement.setInt(2, newRevision);
                statement.setString(3, timestamp);
                statement.setString(4, taskId);
                statement.executeUpdate();
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("reason", reason == null ? "" : reason);
            payload.put("revision", newRevision);
            payload.put("added", addedIds);
            payload.put("removed", removedIds);
            insertEvent(taskId, "plan.revised", mapper.writeValueAsString(payload));
            writeCheckpoint(taskId);
            return getTask(taskId);
        });
    }

    public synchronized List<AttemptRow> attempts(String taskId) {
        List<AttemptRow> attempts = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("SELECT attempt_id,task_id,node_id,plan_id,attempt_no,status,started_at,ended_at,error_json,result_json FROM attempts WHERE task_id=? ORDER BY rowid")) {
            statement.setString(1, taskId);
            try (ResultSet row = statement.executeQuery()) {
                while (row.next()) {
                    attempts.add(new AttemptRow(row.getString(1), row.getString(2), row.getString(3), row.getString(4),
                            row.getInt(5), row.getString(6), row.getString(7), row.getString(8), row.getString(9), row.getString(10)));
                }
            }
            return attempts;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    public synchronized List<EventRow> events(String taskId) {
        List<EventRow> events = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("SELECT event_seq,event_id,task_id,type,occurred_at,payload_json FROM events WHERE task_id=? ORDER BY event_seq")) {
            statement.setString(1, taskId);
            try (ResultSet row = statement.executeQuery()) {
                while (row.next()) {
                    events.add(new EventRow(row.getLong(1), row.getString(2), row.getString(3), row.getString(4), row.getString(5), row.getString(6)));
                }
            }
            return events;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
