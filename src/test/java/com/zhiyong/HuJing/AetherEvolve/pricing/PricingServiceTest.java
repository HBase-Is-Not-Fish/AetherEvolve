package com.zhiyong.HuJing.AetherEvolve.pricing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import com.zhiyong.HuJing.AetherEvolve.ledger.TokenLedgerStore;
import com.zhiyong.HuJing.AetherEvolve.ledger.TokenUsageRecord;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelUsage;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingPolicy;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingPolicyDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingQuote;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Built-in price table behavior, source attribution, persistence and single-active plugin slot.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
class PricingServiceTest {
    @Test
    void builtinTableDefaultsToBasaltOnlyAndPersistsConfiguredRules(@TempDir Path temp) throws Exception {
        WorkRoot workRoot = new WorkRoot(temp.toString());
        TokenLedgerStore ledger = new TokenLedgerStore(workRoot);
        ledger.init();
        ObjectMapper mapper = JsonMapper.builder().build();
        PricingTableStore tables = new PricingTableStore(workRoot, mapper, ledger, "USD");
        tables.init();
        PricingService pricing = new PricingService(tables, new PricingPolicyRegistry());
        try {
            assertEquals("USD", tables.current().currency());
            assertEquals(1, tables.current().rules().size());
            assertEquals("basalt-local", tables.current().rules().get(0).providerId());
            assertEquals("*", tables.current().rules().get(0).modelPattern());
            ModelUsage usage = new ModelUsage(1_000_000L, 500_000L, 1_500_000L, 0L, 0L);
            PricingOutcome local = pricing.quote(usage, "basalt-local", "config", "any-dynamic-model");
            assertEquals("priced", local.status());
            assertEquals("builtin:price-table", local.policy());
            assertEquals(0.0, local.totalCost(), 1e-12);
            PricingOutcome unknown = pricing.quote(usage, "unconfigured-source", "config", "any-dynamic-model");
            assertEquals("unpriced", unknown.status());
            assertNull(unknown.totalCost());

            Map<String, Object> matching = Map.of("providerId", "custom-src", "modelPattern", "model-*",
                    "promptPerMillion", 2.0, "completionPerMillion", 6.0, "note", "fixture rate");
            tables.update(Map.of("currency", "USD", "rules", List.of(
                    Map.of("providerId", "basalt-local", "modelPattern", "*", "promptPerMillion", 0.0, "completionPerMillion", 0.0),
                    matching)));
            assertEquals(2, tables.current().rules().size());
            PricingOutcome custom = pricing.quote(usage, "custom-src", "config", "model-alpha-2026");
            assertEquals("priced", custom.status());
            assertEquals(2.0, custom.promptCost(), 1e-9);
            assertEquals(3.0, custom.completionCost(), 1e-9);
            assertEquals(5.0, custom.totalCost(), 1e-9);
            assertEquals("fixture rate", custom.note());
            assertEquals("unpriced", pricing.quote(usage, "custom-src", "config", "other-model").status());
            assertEquals("unpriced", pricing.quote(usage, "another-src", "config", "model-alpha-2026").status());

            ApiException negative = assertThrows(ApiException.class, () -> tables.update(Map.of("rules", List.of(
                    Map.of("providerId", "bad", "modelPattern", "*", "promptPerMillion", -1.0, "completionPerMillion", 0.0)))));
            assertEquals("PRICING_CONFIG_INVALID", negative.code());
            ApiException invalidCurrency = assertThrows(ApiException.class, () -> tables.update(Map.of("currency", "U1")));
            assertEquals("PRICING_CONFIG_INVALID", invalidCurrency.code());
            assertEquals(2, tables.current().rules().size());

            String file = Files.readString(temp.resolve(".aether/pricing/price-table.json"));
            assertTrue(file.contains("custom-src"), file);
            assertTrue(file.contains("model-*"), file);
            PricingTableStore reopenedTables = new PricingTableStore(workRoot, mapper, ledger, "USD");
            reopenedTables.init();
            assertEquals(2, reopenedTables.current().rules().size());
            PricingService reopenedPricing = new PricingService(reopenedTables, new PricingPolicyRegistry());
            try {
                assertEquals(5.0, reopenedPricing.quote(usage, "custom-src", "config", "model-alpha-2026").totalCost(), 1e-9);
            } finally {
                reopenedPricing.close();
            }

            long now = Instant.parse("2026-01-15T10:00:00Z").toEpochMilli();
            ledger.record(new TokenUsageRecord("mc-price-lock", now, now, 10L, "custom-src", "config", "model-alpha-2026",
                    "model-chat", null, null, "AetherEvolve", false, "succeeded", null, 10L, 5L, 15L, 0L, 0L,
                    new PricingOutcome("unpriced", "builtin:price-table", "USD", null, null, null, false, "test"), "live"));
            ApiException locked = assertThrows(ApiException.class, () -> tables.update(Map.of("currency", "EUR")));
            assertEquals("PRICING_CURRENCY_LOCKED", locked.code());
            assertEquals("USD", tables.current().currency());

            PricingOutcome missing = pricing.quote(null, "custom-src", "config", "model-alpha-2026");
            assertEquals("usage_missing", missing.status());
            assertNull(missing.totalCost());
            assertFalse(missing.fallback());
        } finally {
            pricing.close();
            ledger.close();
        }
    }

    @Test
    void pluginSlotEnforcesSingleActiveOwnerAndValidatesPolicyNames() {
        PricingPolicyRegistry registry = new PricingPolicyRegistry();
        PricingPolicy first = pricingPolicy("fixture.one", "2.0");
        PricingPolicy second = pricingPolicy("fixture.two", "3.0");
        registry.activateGeneration("plugin.first", "1.0.0", "gen-1", List.of(first));
        Map<String, Object> description = registry.describe();
        assertEquals("plugin.first", description.get("owner"));
        assertEquals("plugin:plugin.first@1.0.0:fixture.one", description.get("source"));
        ApiException occupied = assertThrows(ApiException.class,
                () -> registry.activateGeneration("plugin.second", "1.0.0", "gen-2", List.of(second)));
        assertEquals("PRICING_POLICY_OCCUPIED", occupied.code());
        assertEquals("plugin.first", registry.active().owner());
        registry.removeOwner("plugin.second");
        assertEquals("plugin.first", registry.active().owner());
        registry.removeOwner("plugin.first");
        assertNull(registry.active());

        ApiException tooMany = assertThrows(ApiException.class,
                () -> registry.activateGeneration("plugin.many", "1.0.0", "gen-3", List.of(first, second)));
        assertEquals("PRICING_POLICY_INVALID", tooMany.code());
        PricingPolicy invalid = pricingPolicy("bad name", "1.0");
        ApiException invalidName = assertThrows(ApiException.class,
                () -> registry.activateGeneration("plugin.invalid", "1.0.0", "gen-4", List.of(invalid)));
        assertEquals("PRICING_POLICY_INVALID", invalidName.code());
    }

    private static PricingPolicy pricingPolicy(String name, String rate) {
        return new PricingPolicy() {
            @Override
            public PricingPolicyDescriptor descriptor() {
                return new PricingPolicyDescriptor(name, "Fixture Policy", "unit fixture");
            }

            @Override
            public PricingQuote quote(com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingRequest request) {
                double cost = Double.parseDouble(rate) / 1_000_000.0;
                return new PricingQuote(request.currency(), cost, 0.0, cost, "fixture");
            }
        };
    }
}
