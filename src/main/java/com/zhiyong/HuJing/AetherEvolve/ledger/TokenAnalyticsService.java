package com.zhiyong.HuJing.AetherEvolve.ledger;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.pricing.PricingService;

/**
 * Per-request aggregation over the SQLite ledger. No aggregate is kept as an in-memory source of truth.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Service
public class TokenAnalyticsService {
    private static final Logger log = LoggerFactory.getLogger(TokenAnalyticsService.class);
    private static final DateTimeFormatter MINUTE_LABEL = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter FULL_MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter HOUR_LABEL = DateTimeFormatter.ofPattern("MM-dd HH:00");
    private static final DateTimeFormatter FULL_HOUR = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:00");
    private static final DateTimeFormatter FULL_DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter MONTH_LABEL = DateTimeFormatter.ofPattern("yyyy-MM");
    private static final DateTimeFormatter YEAR_LABEL = DateTimeFormatter.ofPattern("yyyy");
    private final TokenLedgerStore store;
    private final PricingService pricing;
    private final ZoneId zone;

    public TokenAnalyticsService(TokenLedgerStore store, PricingService pricing,
                                 @Value("${aether.tokens.time-zone:}") String configuredZone) {
        this.store = store;
        this.pricing = pricing;
        ZoneId selected;
        if (configuredZone == null || configuredZone.isBlank()) {
            selected = ZoneId.systemDefault();
        } else {
            try {
                selected = ZoneId.of(configuredZone.trim());
            } catch (Exception exception) {
                log.warn("token.analytics.timezone.invalid configured={} fallback={}", configuredZone, ZoneId.systemDefault());
                selected = ZoneId.systemDefault();
            }
        }
        this.zone = selected;
    }

    public Map<String, Object> analytics(String granularity, Integer requestedLimit, TokenFilter filter, Long requestedNowMs) {
        Grain grain = Grain.parse(granularity);
        int limit = resolveLimit(grain, requestedLimit);
        long nowMs = requestedNowMs == null ? System.currentTimeMillis() : requestedNowMs;
        TokenFilter effectiveFilter = filter == null ? TokenFilter.empty() : filter;
        Window window = buildWindow(grain, limit, nowMs);
        List<TokenUsageRecord> rows = store.query(window.fromMs(), window.toMs(), effectiveFilter);
        String currency = pricing.currency();

        List<Agg> bucketAggs = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            bucketAggs.add(new Agg());
        }
        Agg total = new Agg();
        Map<ModelKey, List<Agg>> modelCells = new LinkedHashMap<>();
        Map<ModelKey, Agg> modelTotals = new LinkedHashMap<>();
        Map<String, Agg> taskTotals = new LinkedHashMap<>();
        Map<String, Agg> sessionTotals = new LinkedHashMap<>();
        Map<String, Agg> featureTotals = new LinkedHashMap<>();
        Map<String, Agg> callerTotals = new LinkedHashMap<>();
        Map<String, Integer> modelNameCounts = new LinkedHashMap<>();

        for (TokenUsageRecord row : rows) {
            int bucketIndex = findBucket(window.buckets(), row.occurredAtMs());
            if (bucketIndex < 0) {
                continue;
            }
            bucketAggs.get(bucketIndex).add(row);
            total.add(row);
            ModelKey key = new ModelKey(row.providerId(), row.providerSource(), row.model());
            modelCells.computeIfAbsent(key, ignored -> emptyAggs(limit)).get(bucketIndex).add(row);
            modelTotals.computeIfAbsent(key, ignored -> new Agg()).add(row);
            group(taskTotals, row.taskId()).add(row);
            group(sessionTotals, row.sessionId()).add(row);
            group(featureTotals, row.feature()).add(row);
            group(callerTotals, row.caller()).add(row);
        }

        // Disambiguate a model name only when the same name appears under multiple provider/model keys.
        for (ModelKey key : modelTotals.keySet()) {
            modelNameCounts.merge(key.model(), 1, Integer::sum);
        }

        List<Map<String, Object>> byModel = new ArrayList<>();
        for (Map.Entry<ModelKey, Agg> entry : modelTotals.entrySet()) {
            ModelKey key = entry.getKey();
            Agg aggregate = entry.getValue();
            Map<String, Object> item = aggregate.summary(currency);
            item.put("key", key.key());
            item.put("providerId", key.providerId());
            item.put("providerSource", key.providerSource());
            item.put("model", key.model());
            item.put("label", modelLabel(key, modelNameCounts));
            item.put("sharePercent", share(aggregate, total));
            byModel.add(item);
        }
        byModel.sort(Comparator.comparingLong((Map<String, Object> item) -> sortTokens(item)).reversed()
                .thenComparing(item -> String.valueOf(item.get("label"))));

        List<ModelKey> orderedModels = new ArrayList<>(modelTotals.keySet());
        orderedModels.sort(Comparator.comparing((ModelKey key) -> modelLabel(key, modelNameCounts))
                .thenComparing(ModelKey::providerId).thenComparing(ModelKey::model));
        List<Map<String, Object>> models = new ArrayList<>();
        for (ModelKey key : orderedModels) {
            List<Agg> cells = modelCells.get(key);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", key.key());
            item.put("providerId", key.providerId());
            item.put("providerSource", key.providerSource());
            item.put("model", key.model());
            item.put("label", modelLabel(key, modelNameCounts));
            List<Object> requests = new ArrayList<>(limit);
            List<Object> promptTokens = new ArrayList<>(limit);
            List<Object> completionTokens = new ArrayList<>(limit);
            List<Object> totalTokens = new ArrayList<>(limit);
            List<Object> estimatedCost = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                Agg cell = cells.get(i);
                requests.add(cell.requests);
                promptTokens.add(cell.series(cell.promptTokens, cell.promptKnown));
                completionTokens.add(cell.series(cell.completionTokens, cell.completionKnown));
                totalTokens.add(cell.series(cell.totalTokens, cell.totalKnown));
                estimatedCost.add(cell.seriesCost());
            }
            item.put("requests", requests);
            item.put("promptTokens", promptTokens);
            item.put("completionTokens", completionTokens);
            item.put("totalTokens", totalTokens);
            item.put("estimatedCost", estimatedCost);
            models.add(item);
        }

        List<Map<String, Object>> buckets = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            Bucket bucket = window.buckets().get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("startMs", bucket.startMs());
            item.put("endMs", bucket.endMs());
            item.put("label", bucket.label());
            item.put("fullLabel", bucket.fullLabel());
            item.putAll(bucketAggs.get(i).summary(currency));
            buckets.add(item);
        }
        List<Map<String, Object>> byTask = groups(taskTotals, "taskId", "未归属任务", currency);
        List<Map<String, Object>> bySession = groups(sessionTotals, "sessionId", "未归属会话", currency);
        List<Map<String, Object>> byFeature = groups(featureTotals, "feature", "未标注功能", currency);
        List<Map<String, Object>> byCaller = groups(callerTotals, "caller", "未标注调用者", currency);

        Map<String, Object> summary = total.summary(currency);
        summary.put("modelCount", byModel.size());
        Map<String, Object> pricingInfo = new LinkedHashMap<>(pricing.summary());
        pricingInfo.put("fallbackRequests", total.pricingFallbackRequests);
        pricingInfo.put("unpricedRequests", total.unpricedRequests);
        pricingInfo.put("pricedRequests", total.pricedRequests);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("available", true);
        result.put("generatedAt", Instant.ofEpochMilli(nowMs).toString());
        result.put("granularity", grain.key);
        result.put("granularityLabel", grain.label);
        result.put("rangeLabel", rangeLabel(grain, limit));
        result.put("timeZone", zone.getId());
        result.put("fromMs", window.fromMs());
        result.put("toMs", window.toMs());
        result.put("bucketCount", limit);
        result.put("hasData", total.requests > 0);
        result.put("currency", currency);
        result.put("filters", effectiveFilter.toMap());
        result.put("summary", summary);
        result.put("pricing", pricingInfo);
        result.put("buckets", buckets);
        result.put("models", models);
        result.put("byModel", byModel);
        result.put("byTask", byTask);
        result.put("bySession", bySession);
        result.put("byFeature", byFeature);
        result.put("byCaller", byCaller);
        return result;
    }

    /**
     * Backwards-compatible token block for /observability/overview, now sourced from SQLite.
     */
    public Map<String, Object> overviewTokens() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            Map<String, Object> data = analytics("total", 1, TokenFilter.empty(), null);
            @SuppressWarnings("unchecked")
            Map<String, Object> summary = (Map<String, Object>) data.get("summary");
            result.put("available", true);
            result.put("reason", null);
            result.put("requests", summary.get("requests"));
            result.put("promptTokens", summary.get("promptTokens"));
            result.put("completionTokens", summary.get("completionTokens"));
            result.put("totalTokens", summary.get("totalTokens"));
            result.put("estimatedCost", summary.get("estimatedCost"));
            result.put("currency", data.get("currency"));
            result.put("byModel", data.get("byModel"));
            result.put("byTask", data.get("byTask"));
            result.put("pricing", data.get("pricing"));
            result.put("pricedRequests", summary.get("pricedRequests"));
            result.put("unpricedRequests", summary.get("unpricedRequests"));
            result.put("usageUnknownRequests", summary.get("usageUnknownRequests"));
            result.put("generatedAt", data.get("generatedAt"));
            return result;
        } catch (Exception exception) {
            log.warn("token.analytics.overview.failed reason={}", exception.toString());
            result.put("available", false);
            result.put("reason", "Token账本暂不可用: " + exception.getClass().getSimpleName());
            result.put("requests", 0);
            result.put("promptTokens", null);
            result.put("completionTokens", null);
            result.put("totalTokens", null);
            result.put("estimatedCost", null);
            result.put("currency", null);
            result.put("byModel", List.of());
            result.put("byTask", List.of());
            result.put("pricing", Map.of());
            return result;
        }
    }

    private static int resolveLimit(Grain grain, Integer requested) {
        if (grain == Grain.TOTAL) {
            return 1;
        }
        if (requested == null) {
            return grain.defaultLimit;
        }
        if (requested < 1 || requested > grain.maxLimit) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "TOKEN_LIMIT_INVALID",
                    grain.key + " 的 limit 必须在 1.." + grain.maxLimit + " 之间");
        }
        return requested;
    }

    private Window buildWindow(Grain grain, int limit, long nowMs) {
        if (grain == Grain.TOTAL) {
            Bucket bucket = new Bucket(0L, nowMs + 1, "全部", "全部历史");
            return new Window(0L, nowMs + 1, List.of(bucket));
        }
        ZonedDateTime now = Instant.ofEpochMilli(nowMs).atZone(zone);
        ZonedDateTime currentEnd = switch (grain) {
            case MINUTE -> now.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
            case HOUR -> now.truncatedTo(ChronoUnit.HOURS).plusHours(1);
            case DAY -> now.toLocalDate().plusDays(1).atStartOfDay(zone);
            case WEEK -> now.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(1).atStartOfDay(zone);
            case MONTH -> YearMonth.from(now).plusMonths(1).atDay(1).atStartOfDay(zone);
            case YEAR -> LocalDate.of(now.getYear() + 1, 1, 1).atStartOfDay(zone);
            case TOTAL -> throw new IllegalStateException("total handled above");
        };
        List<Bucket> buckets = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            int remaining = limit - i;
            ZonedDateTime start;
            ZonedDateTime end;
            switch (grain) {
                case MINUTE -> {
                    start = currentEnd.minusMinutes(remaining);
                    end = currentEnd.minusMinutes(remaining - 1);
                }
                case HOUR -> {
                    start = currentEnd.minusHours(remaining);
                    end = currentEnd.minusHours(remaining - 1);
                }
                case DAY -> {
                    start = currentEnd.minusDays(remaining);
                    end = currentEnd.minusDays(remaining - 1);
                }
                case WEEK -> {
                    start = currentEnd.minusWeeks(remaining);
                    end = currentEnd.minusWeeks(remaining - 1);
                }
                case MONTH -> {
                    start = currentEnd.minusMonths(remaining);
                    end = currentEnd.minusMonths(remaining - 1);
                }
                case YEAR -> {
                    start = currentEnd.minusYears(remaining);
                    end = currentEnd.minusYears(remaining - 1);
                }
                default -> throw new IllegalStateException("unsupported grain");
            }
            buckets.add(bucket(grain, start, end));
        }
        return new Window(buckets.get(0).startMs(), buckets.get(buckets.size() - 1).endMs(), buckets);
    }

    private Bucket bucket(Grain grain, ZonedDateTime start, ZonedDateTime end) {
        String label;
        String full;
        switch (grain) {
            case MINUTE -> {
                label = start.format(MINUTE_LABEL);
                full = start.format(FULL_MINUTE) + " – " + end.format(FULL_MINUTE);
            }
            case HOUR -> {
                label = start.format(HOUR_LABEL);
                full = start.format(FULL_HOUR) + " – " + end.format(FULL_HOUR);
            }
            case DAY -> {
                label = start.format(DateTimeFormatter.ofPattern("MM-dd"));
                full = start.format(FULL_DAY);
            }
            case WEEK -> {
                label = start.format(DateTimeFormatter.ofPattern("MM-dd"));
                full = start.format(FULL_DAY) + " ~ " + end.minusDays(1).format(FULL_DAY);
            }
            case MONTH -> {
                label = start.format(MONTH_LABEL);
                full = label;
            }
            case YEAR -> {
                label = start.format(YEAR_LABEL);
                full = label;
            }
            default -> {
                label = "全部";
                full = "全部历史";
            }
        }
        return new Bucket(start.toInstant().toEpochMilli(), end.toInstant().toEpochMilli(), label, full);
    }

    private static String rangeLabel(Grain grain, int limit) {
        return grain == Grain.TOTAL ? "全部历史" : "最近 " + limit + " " + grain.rangeUnit;
    }

    private static int findBucket(List<Bucket> buckets, long occurredAtMs) {
        int low = 0;
        int high = buckets.size() - 1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            Bucket bucket = buckets.get(middle);
            if (occurredAtMs < bucket.startMs()) {
                high = middle - 1;
            } else if (occurredAtMs >= bucket.endMs()) {
                low = middle + 1;
            } else {
                return middle;
            }
        }
        return -1;
    }

    private static List<Agg> emptyAggs(int size) {
        List<Agg> result = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            result.add(new Agg());
        }
        return result;
    }

    private static Agg group(Map<String, Agg> groups, String key) {
        return groups.computeIfAbsent(key == null ? "" : key, ignored -> new Agg());
    }

    private static List<Map<String, Object>> groups(Map<String, Agg> groups, String keyField, String missingLabel, String currency) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, Agg> entry : groups.entrySet()) {
            Map<String, Object> item = entry.getValue().summary(currency);
            item.put(keyField, entry.getKey().isEmpty() ? null : entry.getKey());
            item.put("label", entry.getKey().isEmpty() ? missingLabel : entry.getKey());
            result.add(item);
        }
        result.sort(Comparator.comparingLong((Map<String, Object> item) -> sortTokens(item)).reversed()
                .thenComparingLong(item -> numberOrZero(item.get("requests")))
                .thenComparing(item -> String.valueOf(item.get("label"))));
        return result;
    }

    private static String modelLabel(ModelKey key, Map<String, Integer> nameCounts) {
        if (nameCounts.getOrDefault(key.model(), 0) > 1) {
            return key.model() + " · " + (key.providerId().isBlank() ? "未解析来源" : key.providerId());
        }
        return key.model();
    }

    private static Double share(Agg aggregate, Agg total) {
        if (aggregate.totalKnown == 0 || total.totalTokens <= 0) {
            return null;
        }
        return round2(aggregate.totalTokens * 100.0 / total.totalTokens);
    }

    private static long sortTokens(Map<String, Object> item) {
        Object value = item.get("totalTokens");
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static long numberOrZero(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private enum Grain {
        MINUTE("minute", "分钟", "分钟", 60, 360),
        HOUR("hour", "小时", "小时", 24, 168),
        DAY("day", "天", "天", 30, 366),
        WEEK("week", "周", "周", 12, 52),
        MONTH("month", "月", "个月", 12, 60),
        YEAR("year", "年", "年", 5, 20),
        TOTAL("total", "总计", "", 1, 1);

        private final String key;
        private final String label;
        private final String rangeUnit;
        private final int defaultLimit;
        private final int maxLimit;

        Grain(String key, String label, String rangeUnit, int defaultLimit, int maxLimit) {
            this.key = key;
            this.label = label;
            this.rangeUnit = rangeUnit;
            this.defaultLimit = defaultLimit;
            this.maxLimit = maxLimit;
        }

        private static Grain parse(String value) {
            String normalized = value == null ? "hour" : value.trim().toLowerCase(Locale.ROOT);
            for (Grain grain : values()) {
                if (grain.key.equals(normalized)) {
                    return grain;
                }
            }
            throw new ApiException(HttpStatus.BAD_REQUEST, "TOKEN_GRANULARITY_INVALID",
                    "granularity必须为 minute/hour/day/week/month/year/total");
        }
    }

    private record Bucket(long startMs, long endMs, String label, String fullLabel) {
    }

    private record Window(long fromMs, long toMs, List<Bucket> buckets) {
    }

    private record ModelKey(String providerId, String providerSource, String model) {
        private String key() {
            return providerId + "\u0000" + model;
        }
    }

    private static final class Agg {
        private long requests;
        private long succeeded;
        private long failed;
        private long canceled;
        private long promptTokens;
        private long completionTokens;
        private long totalTokens;
        private long cachedPromptTokens;
        private long reasoningTokens;
        private long promptKnown;
        private long completionKnown;
        private long totalKnown;
        private long cachedKnown;
        private long reasoningKnown;
        private long usageUnknownRequests;
        private long pricedRequests;
        private long unpricedRequests;
        private long pricingFallbackRequests;
        private double cost;
        private final List<Long> durations = new ArrayList<>();
        private Long firstCallAtMs;
        private Long lastCallAtMs;

        private void add(TokenUsageRecord row) {
            requests++;
            if ("succeeded".equals(row.status())) {
                succeeded++;
            } else if ("failed".equals(row.status())) {
                failed++;
            } else if ("canceled".equals(row.status())) {
                canceled++;
            }
            boolean known = false;
            if (row.promptTokens() != null) {
                promptTokens += row.promptTokens();
                promptKnown++;
                known = true;
            }
            if (row.completionTokens() != null) {
                completionTokens += row.completionTokens();
                completionKnown++;
                known = true;
            }
            if (row.totalTokens() != null) {
                totalTokens += row.totalTokens();
                totalKnown++;
                known = true;
            }
            if (row.cachedPromptTokens() != null) {
                cachedPromptTokens += row.cachedPromptTokens();
                cachedKnown++;
                known = true;
            }
            if (row.reasoningTokens() != null) {
                reasoningTokens += row.reasoningTokens();
                reasoningKnown++;
                known = true;
            }
            if (!known) {
                usageUnknownRequests++;
            }
            if (row.pricing().isPriced()) {
                pricedRequests++;
                cost += row.pricing().totalCost();
            } else {
                unpricedRequests++;
            }
            if (row.pricing().fallback()) {
                pricingFallbackRequests++;
            }
            if (row.durationMs() != null) {
                durations.add(row.durationMs());
            }
            if (row.occurredAtMs() != 0) {
                if (firstCallAtMs == null || row.occurredAtMs() < firstCallAtMs) {
                    firstCallAtMs = row.occurredAtMs();
                }
                if (lastCallAtMs == null || row.occurredAtMs() > lastCallAtMs) {
                    lastCallAtMs = row.occurredAtMs();
                }
            }
        }

        private Map<String, Object> summary(String currency) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("requests", requests);
            result.put("succeeded", succeeded);
            result.put("failed", failed);
            result.put("canceled", canceled);
            result.put("promptTokens", summaryLong(promptTokens, promptKnown));
            result.put("completionTokens", summaryLong(completionTokens, completionKnown));
            result.put("totalTokens", summaryLong(totalTokens, totalKnown));
            result.put("cachedPromptTokens", summaryLong(cachedPromptTokens, cachedKnown));
            result.put("reasoningTokens", summaryLong(reasoningTokens, reasoningKnown));
            result.put("usageUnknownRequests", usageUnknownRequests);
            result.put("knownUsageRequests", requests - usageUnknownRequests);
            result.put("pricedRequests", pricedRequests);
            result.put("unpricedRequests", unpricedRequests);
            result.put("pricingFallbackRequests", pricingFallbackRequests);
            result.put("estimatedCost", summaryCost());
            result.put("currency", currency);
            result.put("averageDurationMs", averageDuration());
            result.put("p95DurationMs", p95Duration());
            result.put("firstCallAtMs", firstCallAtMs);
            result.put("lastCallAtMs", lastCallAtMs);
            return result;
        }

        private Long summaryLong(long sum, long known) {
            if (requests == 0) {
                return 0L;
            }
            return known == 0 ? null : sum;
        }

        private Double summaryCost() {
            if (requests == 0) {
                return 0.0;
            }
            return pricedRequests == 0 ? null : round(this.cost);
        }

        private Double seriesCost() {
            if (requests == 0) {
                return 0.0;
            }
            return pricedRequests == 0 ? null : round(this.cost);
        }

        private Long series(long sum, long known) {
            if (requests == 0) {
                return 0L;
            }
            return known == 0 ? null : sum;
        }

        private Double averageDuration() {
            if (durations.isEmpty()) {
                return null;
            }
            long sum = 0;
            for (long value : durations) {
                sum += value;
            }
            return round2(sum / (double) durations.size());
        }

        private Long p95Duration() {
            if (durations.isEmpty()) {
                return null;
            }
            List<Long> sorted = new ArrayList<>(durations);
            sorted.sort(Long::compareTo);
            int index = Math.max(0, (int) Math.ceil(sorted.size() * 0.95) - 1);
            return sorted.get(index);
        }

        private static double round(double value) {
            return Math.round(value * 1_000_000_000_000.0) / 1_000_000_000_000.0;
        }
    }
}
