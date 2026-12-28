package com.zhiyong.HuJing.AetherEvolve.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import com.zhiyong.HuJing.AetherEvolve.ledger.TokenLedgerStore;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * O0 migration, reopen persistence, idempotent append and explicit ingest-failure journaling.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
class ExecutionEventStoreTest {
    @Test
    void additiveSchemaV3ReopensPersistedEventAndRejectsDuplicateId(@TempDir Path temp) throws Exception {
        WorkRoot workRoot = new WorkRoot(temp.toString());
        TokenLedgerStore tokenLedger = new TokenLedgerStore(workRoot);
        tokenLedger.init();
        ObjectMapper mapper = JsonMapper.builder().build();
        ExecutionEventStore store = new ExecutionEventStore(workRoot, mapper);
        store.init();
        ExecutionEventDraft draft = draft("task-store", "att-store", "event-store-1");
        try {
            ExecutionEventStore.AppendResult first = store.append(draft);
            ExecutionEventStore.AppendResult replay = store.append(draft);
            assertTrue(first.inserted());
            assertFalse(replay.inserted());
            assertEquals(first.localSeq(), replay.localSeq());
            assertEquals(1, store.stats().eventCount());
            assertTrue(store.stats().schemaVersions().containsAll(List.of(2, 3)), store.stats().schemaVersions().toString());
            store.close();

            ExecutionEventStore reopened = new ExecutionEventStore(workRoot, mapper);
            reopened.init();
            try {
                assertEquals(1, reopened.stats().eventCount());
                List<ExecutionEvent> events = reopened.query("task-store", null, null, null, null, 0, 10);
                assertEquals(1, events.size());
                assertEquals("event-store-1", events.get(0).eventId());
                assertEquals("task-store", events.get(0).taskId());
                assertEquals("att-store", events.get(0).attemptId());
                assertEquals(1, events.get(0).schemaVersion());
                assertEquals("started", events.get(0).status());
                assertNotNull(events.get(0).payloadSha256());
                assertTrue(events.get(0).occurredAt().endsWith("Z"));
                assertTrue(reopened.stats().schemaVersions().contains(3));
            } finally {
                reopened.close();
            }
        } finally {
            store.close();
            tokenLedger.close();
        }
    }

    @Test
    void ingestFailureIsJournaledWithoutThrowingOrCopyingPayload(@TempDir Path temp) throws Exception {
        WorkRoot workRoot = new WorkRoot(temp.toString());
        ObjectMapper mapper = JsonMapper.builder().build();
        ExecutionEventStore store = new ExecutionEventStore(workRoot, mapper);
        store.init();
        store.close();
        ExecutionIngestHealthStore health = new ExecutionIngestHealthStore(workRoot, mapper);
        ExecutionEventPublisher publisher = new ExecutionEventPublisher(store, health);
        ExecutionEventDraft draft = new ExecutionEventDraft(
                "event-store-failure", "tool.call.started", System.currentTimeMillis(), "core.tool", "AetherEvolve",
                null, "task-failure", null, null, null, null, null, "tc-failure", "task-failure", null,
                "running", Map.of("privateNote", "failure-secret"), null);
        ExecutionEventPublisher.Published published = publisher.publish(draft);
        assertTrue(published.failed());
        assertFalse(published.inserted());
        Map<String, Object> snapshot = health.snapshot();
        assertEquals(true, snapshot.get("available"));
        assertEquals(1, ((Number) snapshot.get("writeFailures")).intValue());
        assertNotNull(snapshot.get("lastFailure"));
        assertFalse(Files.readString(workRoot.path().resolve(".aether/execution/ingest-failures.jsonl")).contains("failure-secret"));
    }

    private static ExecutionEventDraft draft(String taskId, String attemptId, String eventId) {
        return new ExecutionEventDraft(
                eventId, "dag.attempt.started", System.currentTimeMillis(), "core.dag", "AetherEvolve",
                null, taskId, "plan-store", 1, "node-store", attemptId, null, null,
                taskId, null, "started", Map.of("nodeKind", "tool"), null);
    }
}
