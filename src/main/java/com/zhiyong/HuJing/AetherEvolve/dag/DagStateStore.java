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
import java.util.List;
import java.util.Map;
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

    public record NodeRow(String planId, DagNodeSpec spec, String state, String attemptId, String resultJson) {
    }

    public record AttemptRow(String attemptId, String taskId, String nodeId, String planId, int attemptNo,
                             String status, String startedAt, String endedAt, String errorJson, String resultJson) {
    }

    public record EventRow(long eventSeq, String eventId, String taskId, String type, String occurredAt, String payloadJson) {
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
            }
            log.info("dag.state.ready path={} schema=1", workRoot.path().resolve(".aether/state.sqlite"));
        } catch (Exception exception) {
            throw new IllegalStateException("无法初始化DAG状态库: " + exception.getMessage(), exception);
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
        try (PreparedStatement statement = connection.prepareStatement("SELECT n.node_id,s.status,s.attempt_id FROM nodes n LEFT JOIN node_states s ON s.task_id=? AND s.node_id=n.node_id WHERE n.plan_id=? ORDER BY n.rowid")) {
            statement.setString(1, taskId);
            statement.setString(2, task.planId());
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    Map<String, Object> node = new LinkedHashMap<>();
                    node.put("nodeId", result.getString(1));
                    node.put("status", result.getString(2));
                    node.put("attemptId", result.getString(3));
                    nodes.add(node);
                }
            }
        }
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("taskId", taskId);
        state.put("status", task.status());
        state.put("planId", task.planId());
        state.put("revision", task.revision());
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
        try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery("SELECT task_id FROM tasks WHERE status IN ('created','running') ORDER BY created_at")) {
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
        try (PreparedStatement statement = connection.prepareStatement("SELECT n.spec_json,s.status,s.attempt_id,s.result_json FROM nodes n LEFT JOIN node_states s ON s.task_id=? AND s.node_id=n.node_id WHERE n.plan_id=? ORDER BY n.rowid")) {
            statement.setString(1, taskId);
            statement.setString(2, planId);
            try (ResultSet row = statement.executeQuery()) {
                while (row.next()) {
                    DagNodeSpec spec = mapper.readValue(row.getString(1), DagNodeSpec.class);
                    nodes.add(new NodeRow(planId, spec, row.getString(2), row.getString(3), row.getString(4)));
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
            try (PreparedStatement statement = connection.prepareStatement("UPDATE node_states SET status='running',attempt_id=?,result_json=NULL,updated_at=? WHERE task_id=? AND node_id=?")) {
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
            try (PreparedStatement statement = connection.prepareStatement("UPDATE node_states SET status=?,result_json=?,updated_at=? WHERE task_id=? AND node_id=?")) {
                statement.setString(1, nodeStatus);
                statement.setString(2, resultJson);
                statement.setString(3, timestamp);
                statement.setString(4, taskId);
                statement.setString(5, nodeId);
                statement.executeUpdate();
            }
            insertEvent(taskId, "node." + nodeStatus, payloadJson);
            writeCheckpoint(taskId);
            return null;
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
                try (PreparedStatement update = connection.prepareStatement("UPDATE node_states SET status='unknown',result_json=?,updated_at=? WHERE task_id=? AND node_id=? AND status='running'")) {
                    update.setString(1, error);
                    update.setString(2, timestamp);
                    update.setString(3, taskId);
                    update.setString(4, nodeId);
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
            try (PreparedStatement statement = connection.prepareStatement("UPDATE node_states SET status='pending',attempt_id=NULL,result_json=NULL,updated_at=? WHERE task_id=? AND node_id=? AND status='unknown'")) {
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
