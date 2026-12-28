package com.zhiyong.HuJing.AetherEvolve.pricing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelUsage;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingPolicyDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingQuote;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingRequest;

/**
 * Resolves one price snapshot: active plugin policy first, built-in price table on absence/failure.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Service
public class PricingService {
    private static final Logger log = LoggerFactory.getLogger(PricingService.class);
    private static final long PLUGIN_TIMEOUT_MS = 1500;
    private final PricingTableStore tables;
    private final PricingPolicyRegistry registry;
    private final ExecutorService executor = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("aether-pricing-", 0).factory());

    public PricingService(PricingTableStore tables, PricingPolicyRegistry registry) {
        this.tables = tables;
        this.registry = registry;
    }

    @PreDestroy
    public void close() {
        executor.shutdownNow();
    }

    public String currency() {
        return tables.current().currency();
    }

    /**
     * Estimates one model call. Never throws for plugin failures; failures become a fallback snapshot.
     */
    public PricingOutcome quote(ModelUsage usage, String providerId, String providerSource, String model) {
        PriceTable table = tables.current();
        String currency = table.currency();
        PricingPolicyRegistry.Entry active = registry.active();
        boolean hasUsage = usage != null && (usage.promptTokens() != null || usage.completionTokens() != null
                || usage.totalTokens() != null || usage.cachedPromptTokens() != null || usage.reasoningTokens() != null);
        if (!hasUsage) {
            return new PricingOutcome(PricingOutcome.USAGE_MISSING, "none", currency, null, null, null, false, "usage unavailable");
        }
        PricingRequest request = new PricingRequest(currency, providerId, providerSource, model,
                usage.promptTokens(), usage.completionTokens(), usage.totalTokens(),
                usage.cachedPromptTokens(), usage.reasoningTokens());
        boolean fallback = false;
        String fallbackReason = null;
        if (active != null) {
            Future<PricingQuote> future = null;
            try {
                future = executor.submit(() -> active.policy().quote(request));
                PricingQuote quote = future.get(PLUGIN_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (quote == null) {
                    throw new IllegalStateException("plugin returned null quote");
                }
                validateQuote(quote, currency);
                return new PricingOutcome(PricingOutcome.PRICED, active.source(), currency,
                        round(quote.promptCost()), round(quote.completionCost()), round(quote.totalCost()), false, quote.note());
            } catch (TimeoutException exception) {
                if (future != null) {
                    future.cancel(true);
                }
                fallback = true;
                fallbackReason = "plugin timeout";
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                fallback = true;
                fallbackReason = "plugin interrupted";
            } catch (ExecutionException exception) {
                fallback = true;
                fallbackReason = messageOf(exception.getCause());
            } catch (Exception exception) {
                fallback = true;
                fallbackReason = messageOf(exception);
            }
            log.warn("pricing.plugin.fallback policy={} provider={} model={} reason={}",
                    active.source(), providerId, model, fallbackReason);
        }
        PricingRule rule = matchingRule(table, providerId, model);
        String fallbackNote = fallback ? "plugin fallback: " + fallbackReason : "";
        if (rule == null) {
            return new PricingOutcome(PricingOutcome.UNPRICED, "builtin:price-table", currency,
                    null, null, null, fallback, joinNote(fallbackNote, "no matching pricing rule"));
        }
        if (usage.promptTokens() == null || usage.completionTokens() == null) {
            return new PricingOutcome(PricingOutcome.USAGE_MISSING, "builtin:price-table", currency,
                    null, null, null, fallback, joinNote(fallbackNote, "prompt/completion tokens unavailable for built-in pricing"));
        }
        double promptCost = round(usage.promptTokens() / 1_000_000.0 * rule.promptPerMillion());
        double completionCost = round(usage.completionTokens() / 1_000_000.0 * rule.completionPerMillion());
        String ruleNote = rule.note().isBlank() ? "matched " + rule.providerId() + "/" + rule.modelPattern() : rule.note();
        return new PricingOutcome(PricingOutcome.PRICED, "builtin:price-table", currency,
                promptCost, completionCost, round(promptCost + completionCost), fallback, joinNote(fallbackNote, ruleNote));
    }

    public Map<String, Object> describe() {
        PriceTable table = tables.current();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("currency", table.currency());
        result.putAll(tables.tableView());
        Map<String, Object> builtin = new LinkedHashMap<>();
        builtin.put("name", "builtin:price-table");
        builtin.put("displayName", "内置价目表");
        builtin.put("currency", table.currency());
        builtin.put("rulesCount", table.rules().size());
        result.put("tablePolicy", builtin);
        result.put("activePluginPolicy", registry.describe());
        result.put("notes", List.of(
                "Cost is an estimate snapshot at call time; changing the table or policy does not rewrite history.",
                "Rules are evaluated in order; providerId and modelPattern support '*' wildcard.",
                "0.0.5 is single-currency; changing currency after ledger records exist is rejected."));
        return result;
    }

    public Map<String, Object> summary() {
        PriceTable table = tables.current();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("currency", table.currency());
        Map<String, Object> builtin = new LinkedHashMap<>();
        builtin.put("name", "builtin:price-table");
        builtin.put("displayName", "内置价目表");
        builtin.put("currency", table.currency());
        builtin.put("rulesCount", table.rules().size());
        result.put("tablePolicy", builtin);
        result.put("activePluginPolicy", registry.describe());
        return result;
    }

    private static void validateQuote(PricingQuote quote, String expectedCurrency) {
        if (!expectedCurrency.equalsIgnoreCase(quote.currency())) {
            throw new IllegalArgumentException("plugin currency " + quote.currency() + " != host currency " + expectedCurrency);
        }
        if (!Double.isFinite(quote.promptCost()) || quote.promptCost() < 0
                || !Double.isFinite(quote.completionCost()) || quote.completionCost() < 0
                || !Double.isFinite(quote.totalCost()) || quote.totalCost() < 0) {
            throw new IllegalArgumentException("plugin returned invalid cost");
        }
    }

    private static PricingRule matchingRule(PriceTable table, String providerId, String model) {
        for (PricingRule rule : table.rules()) {
            if ((rule.providerId().equals("*") || rule.providerId().equals(providerId)) && globMatches(rule.modelPattern(), model)) {
                return rule;
            }
        }
        return null;
    }

    private static boolean globMatches(String pattern, String value) {
        if (pattern == null || pattern.isBlank() || "*".equals(pattern)) {
            return true;
        }
        StringBuilder regex = new StringBuilder("^");
        for (char character : pattern.toCharArray()) {
            if (character == '*') {
                regex.append(".*");
            } else {
                regex.append(Pattern.quote(String.valueOf(character)));
            }
        }
        regex.append('$');
        return value != null && value.matches(regex.toString());
    }

    private static String joinNote(String first, String second) {
        if (first == null || first.isBlank()) {
            return second == null ? "" : second;
        }
        if (second == null || second.isBlank()) {
            return first;
        }
        return first + "; " + second;
    }

    private static String messageOf(Throwable throwable) {
        if (throwable == null) {
            return "unknown plugin failure";
        }
        String message = throwable.getMessage();
        if (message == null || message.isBlank()) {
            message = throwable.getClass().getSimpleName();
        }
        return message.length() > 200 ? message.substring(0, 200) : message.replace('\n', ' ').replace('\r', ' ');
    }

    private static double round(double value) {
        return Math.round(value * 1_000_000_000_000.0) / 1_000_000_000_000.0;
    }
}
