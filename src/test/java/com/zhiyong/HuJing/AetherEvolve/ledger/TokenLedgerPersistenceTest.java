package com.zhiyong.HuJing.AetherEvolve.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import com.zhiyong.HuJing.AetherEvolve.pricing.PricingOutcome;
import com.zhiyong.HuJing.AetherEvolve.pricing.PricingPolicyRegistry;
import com.zhiyong.HuJing.AetherEvolve.pricing.PricingService;
import com.zhiyong.HuJing.AetherEvolve.pricing.PricingTableStore;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Proves that aggregate views are recomputed from durable SQLite rows, including after a store reopen.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
class TokenLedgerPersistenceTest {
    private static final long NOW = Instant.parse("2026-01-15T10:07:30Z").toEpochMilli();

    @Test
    void ledgerPersistsAcrossReopenAndAggregatesEveryGranularityWithUnknownUsageHonest(@TempDir Path temp) throws Exception {
        WorkRoot workRoot = new WorkRoot(temp.toString());
        TokenLedgerStore store = new TokenLedgerStore(workRoot);
        store.init();
        ObjectMapper mapper = JsonMapper.builder().build();
        PricingTableStore tables = new PricingTableStore(workRoot, mapper, store, "USD");
        tables.init();
        PricingService pricing = new PricingService(tables, new PricingPolicyRegistry());
        TokenAnalyticsService analytics = new TokenAnalyticsService(store, pricing, "UTC");
        try {
            for (TokenUsageRecord record : records()) {
                assertTrue(store.record(record), record.callId());
            }
            assertTrue(Files.isRegularFile(temp.resolve(".aether/state.sqlite")));
            assertEquals(7, store.count());
            assertFalse(store.record(records().get(0)), "duplicate callId must be idempotent");
            assertEquals(7, store.count());

            Map<String, Object> total = analytics.analytics("total", null, TokenFilter.empty(), NOW);
            assertEquals(1, buckets(total).size());
            Map<String, Object> summary = summary(total);
            assertEquals(7, number(summary, "requests"));
            assertEquals(6, number(summary, "succeeded"));
            assertEquals(1, number(summary, "failed"));
            assertEquals(0, number(summary, "canceled"));
            assertEquals(1, number(summary, "usageUnknownRequests"));
            assertEquals(520, number(summary, "promptTokens"));
            assertEquals(210, number(summary, "completionTokens"));
            assertEquals(730, number(summary, "totalTokens"));
            assertEquals(10, number(summary, "cachedPromptTokens"));
            assertEquals(5, number(summary, "reasoningTokens"));
            assertEquals(3, number(summary, "pricedRequests"));
            assertEquals(4, number(summary, "unpricedRequests"));
            assertEquals(0.0035, decimal(summary, "estimatedCost"), 1e-12);
            assertEquals(400.0, decimal(summary, "averageDurationMs"), 1e-9);
            assertEquals(700, number(summary, "p95DurationMs"));
            assertEquals(2, number(summary, "modelCount"));

            List<Map<String, Object>> byModel = list(total, "byModel");
            assertEquals(2, byModel.size());
            assertEquals("beta", byModel.get(0).get("label"));
            assertEquals("beta", byModel.get(0).get("model"));
            assertEquals("p2", byModel.get(0).get("providerId"));
            assertEquals(3, number(byModel.get(0), "requests"));
            assertEquals(475, number(byModel.get(0), "totalTokens"));
            assertNull(byModel.get(0).get("estimatedCost"));
            assertEquals(65.07, decimal(byModel.get(0), "sharePercent"), 1e-9);
            assertEquals("alpha", byModel.get(1).get("label"));
            assertEquals(4, number(byModel.get(1), "requests"));
            assertEquals(255, number(byModel.get(1), "totalTokens"));
            assertEquals(0.0035, decimal(byModel.get(1), "estimatedCost"), 1e-12);
            assertEquals(34.93, decimal(byModel.get(1), "sharePercent"), 1e-9);

            List<Map<String, Object>> models = list(total, "models");
            assertEquals(List.of("alpha", "beta"), models.stream().map(item -> item.get("label")).toList());
            assertEquals(1, ((List<?>) models.get(0).get("requests")).size());
            assertEquals(4, ((Number) ((List<?>) models.get(0).get("requests")).get(0)).intValue());
            assertEquals(170L, ((Number) ((List<?>) models.get(0).get("promptTokens")).get(0)).longValue());
            assertEquals(85L, ((Number) ((List<?>) models.get(0).get("completionTokens")).get(0)).longValue());
            assertEquals(255L, ((Number) ((List<?>) models.get(0).get("totalTokens")).get(0)).longValue());
            assertEquals(3, ((Number) ((List<?>) models.get(1).get("requests")).get(0)).intValue());
            assertEquals(475L, ((Number) ((List<?>) models.get(1).get("totalTokens")).get(0)).longValue());
            assertNull(((List<?>) models.get(1).get("estimatedCost")).get(0));
            assertEquals(2, list(total, "byModel").size());
            assertEquals("t2", list(total, "byTask").get(0).get("taskId"));
            assertEquals(2, number(list(total, "byTask").get(0), "requests"));
            assertEquals(3, number(list(total, "byFeature").get(0), "requests"));
            assertEquals("tool", list(total, "byFeature").get(0).get("feature"));
            assertEquals("c2", list(total, "byCaller").get(0).get("caller"));

            assertBuckets(analytics, "minute", 3, new long[]{1, 1, 0});
            assertBuckets(analytics, "hour", 3, new long[]{0, 1, 2});
            assertBuckets(analytics, "day", 3, new long[]{0, 1, 3});
            assertBuckets(analytics, "week", 3, new long[]{1, 1, 4});
            assertBuckets(analytics, "month", 3, new long[]{0, 2, 5});
            assertBuckets(analytics, "year", 3, new long[]{0, 2, 5});
            assertBuckets(analytics, "total", 1, new long[]{7});
            assertEquals("UTC", analytics.analytics("hour", 3, null, NOW).get("timeZone"));

            Map<String, Object> filtered = analytics.analytics("total", 1,
                    new TokenFilter(null, "alpha", "t1", "s1", "chat", "c1"), NOW);
            assertEquals(2, number(summary(filtered), "requests"));
            assertEquals(150, number(summary(filtered), "totalTokens"));
            assertEquals(1, number(summary(filtered), "usageUnknownRequests"));
            assertEquals(1, list(filtered, "models").size());
            assertEquals("alpha", list(filtered, "models").get(0).get("label"));

            store.close();
            TokenLedgerStore reopened = new TokenLedgerStore(workRoot);
            reopened.init();
            try {
                assertEquals(7, reopened.count());
                List<TokenUsageRecord> rows = reopened.query(0, Long.MAX_VALUE, new TokenFilter(null, "beta", null, null, null, null));
                assertEquals(3, rows.size());
                TokenUsageRecord first = reopened.query(Instant.parse("2026-01-15T10:05:00Z").toEpochMilli(),
                        Instant.parse("2026-01-15T10:06:00Z").toEpochMilli(), TokenFilter.empty()).get(0);
                assertEquals("mc-one", first.callId());
                assertEquals("test:priced", first.pricing().policy());
                assertEquals(0.002, first.pricing().totalCost(), 1e-12);
                assertEquals(5L, first.reasoningTokens());
            } finally {
                reopened.close();
            }
        } finally {
            store.close();
            pricing.close();
        }
    }

    @Test
    void sameModelNameAcrossSourcesIsDisambiguatedDynamically(@TempDir Path temp) throws Exception {
        WorkRoot workRoot = new WorkRoot(temp.toString());
        TokenLedgerStore store = new TokenLedgerStore(workRoot);
        store.init();
        ObjectMapper mapper = JsonMapper.builder().build();
        PricingTableStore tables = new PricingTableStore(workRoot, mapper, store, "USD");
        tables.init();
        PricingService pricing = new PricingService(tables, new PricingPolicyRegistry());
        TokenAnalyticsService analytics = new TokenAnalyticsService(store, pricing, "UTC");
        try {
            store.record(record("mc-shared-a", "2026-01-15T10:00:00Z", "shared-model", "source-a", "config",
                    "task-a", "session-a", "chat", "caller-a", "succeeded", 100L, 50L, 150L,
                    null, null, 10L, unpriced()));
            store.record(record("mc-shared-b", "2026-01-15T10:01:00Z", "shared-model", "source-b", "config",
                    "task-b", "session-b", "tool", "caller-b", "succeeded", 300L, 100L, 400L,
                    null, null, 20L, unpriced()));
            store.record(record("mc-solo", "2026-01-15T10:02:00Z", "solo-model", "source-c", "config",
                    "task-c", "session-c", "chat", "caller-c", "succeeded", 50L, 25L, 75L,
                    null, null, 30L, unpriced()));

            Map<String, Object> data = analytics.analytics("total", null, TokenFilter.empty(), NOW);
            List<Map<String, Object>> byModel = list(data, "byModel");
            assertEquals(3, byModel.size());
            assertEquals("shared-model · source-b", byModel.get(0).get("label"));
            assertEquals("shared-model · source-a", byModel.get(1).get("label"));
            assertEquals("solo-model", byModel.get(2).get("label"));
            assertEquals(3, summary(data).get("modelCount"));

            List<Map<String, Object>> models = list(data, "models");
            assertEquals(3, models.size());
            assertEquals(3, models.stream().map(item -> item.get("key")).distinct().count());
            assertEquals(java.util.Set.of("shared-model · source-a", "shared-model · source-b", "solo-model"),
                    models.stream().map(item -> item.get("label")).collect(java.util.stream.Collectors.toSet()));
            Map<String, Object> sourceB = models.stream().filter(item -> "source-b".equals(item.get("providerId"))).findFirst().orElseThrow();
            assertEquals(400L, ((Number) ((List<?>) sourceB.get("totalTokens")).get(0)).longValue());
            assertEquals(64.0, decimal(byModel.get(0), "sharePercent"), 1e-9);
        } finally {
            store.close();
            pricing.close();
        }
    }

    private static void assertBuckets(TokenAnalyticsService analytics, String granularity, int limit, long[] requests) {
        Map<String, Object> data = analytics.analytics(granularity, limit, TokenFilter.empty(), NOW);
        List<Map<String, Object>> buckets = buckets(data);
        assertEquals(limit, buckets.size(), granularity);
        assertEquals(limit, number(data, "bucketCount"), granularity);
        for (int i = 0; i < limit; i++) {
            assertEquals(requests[i], number(buckets.get(i), "requests"), granularity + " bucket " + i);
            assertTrue(((Number) buckets.get(i).get("startMs")).longValue() < ((Number) buckets.get(i).get("endMs")).longValue());
            assertFalse(String.valueOf(buckets.get(i).get("label")).isBlank());
        }
    }

    private static List<TokenUsageRecord> records() {
        return List.of(
                record("mc-one", "2026-01-15T10:05:30Z", "alpha", "p1", "config", "t1", "s1", "chat", "c1",
                        "succeeded", 100L, 50L, 150L, 10L, 5L, 100L,
                        new PricingOutcome("priced", "test:priced", "USD", 0.001, 0.001, 0.002, false, "test")),
                record("mc-two", "2026-01-15T10:06:10Z", "alpha", "p1", "config", "t1", "s1", "chat", "c1",
                        "failed", null, null, null, null, null, 300L,
                        new PricingOutcome("usage_missing", "none", "USD", null, null, null, false, "usage unavailable")),
                record("mc-three", "2026-01-15T09:10:00Z", "beta", "p2", "plugin", "t2", "s2", "tool", "c2",
                        "succeeded", 300L, 100L, 400L, null, null, 200L, unpriced()),
                record("mc-four", "2026-01-14T23:59:00Z", "alpha", "p1", "config", "t2", "s3", "chat", "c1",
                        "succeeded", 50L, 25L, 75L, null, null, 400L,
                        new PricingOutcome("priced", "test:priced", "USD", 0.0005, 0.0005, 0.001, false, "test")),
                record("mc-five", "2026-01-08T12:00:00Z", "beta", "p2", "plugin", "t3", "s3", "tool", "c2",
                        "succeeded", 10L, 5L, 15L, null, null, 500L, unpriced()),
                record("mc-six", "2025-12-20T12:00:00Z", "alpha", "p1", "config", "t3", "s4", "chat", "c1",
                        "succeeded", 20L, 10L, 30L, null, null, 600L,
                        new PricingOutcome("priced", "test:priced", "USD", 0.0002, 0.0003, 0.0005, false, "test")),
                record("mc-seven", "2025-12-31T23:59:59Z", "beta", "p2", "plugin", "t3", "s5", "tool", "c2",
                        "succeeded", 40L, 20L, 60L, null, null, 700L, unpriced()));
    }

    private static TokenUsageRecord record(String callId, String occurredAt, String model, String providerId,
                                           String providerSource, String taskId, String sessionId, String feature,
                                           String caller, String status, Long prompt, Long completion, Long total,
                                           Long cached, Long reasoning, Long duration, PricingOutcome pricing) {
        long occurred = Instant.parse(occurredAt).toEpochMilli();
        return new TokenUsageRecord(callId, occurred, occurred + duration, duration, providerId, providerSource, model,
                feature, taskId, sessionId, caller, false, status, "failed".equals(status) ? "TEST_FAILURE" : null,
                prompt, completion, total, cached, reasoning, pricing, "live");
    }

    private static PricingOutcome unpriced() {
        return new PricingOutcome("unpriced", "builtin:price-table", "USD", null, null, null, false, "no matching rule");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> summary(Map<String, Object> data) {
        return (Map<String, Object>) data.get("summary");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> buckets(Map<String, Object> data) {
        return (List<Map<String, Object>>) data.get("buckets");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> data, String key) {
        return (List<Map<String, Object>>) data.get(key);
    }

    private static long number(Map<String, Object> data, String key) {
        return ((Number) data.get(key)).longValue();
    }

    private static double decimal(Map<String, Object> data, String key) {
        return ((Number) data.get(key)).doubleValue();
    }
}
