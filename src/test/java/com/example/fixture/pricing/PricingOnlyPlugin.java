package com.example.fixture.pricing;

import java.util.Map;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.PluginContext;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingPolicy;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingPolicyDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingQuote;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingRequest;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.TaiyanPlugin;

/**
 * Fixture for the single-active PricingPolicy slot, including controlled failure modes.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public class PricingOnlyPlugin implements TaiyanPlugin {
    @Override
    public void start(PluginContext context) {
        context.register(new PricingPolicy() {
            @Override
            public PricingPolicyDescriptor descriptor() {
                return new PricingPolicyDescriptor("fixture.flat-pricing", "Fixture Flat Pricing", "integration fixture");
            }

            @Override
            public PricingQuote quote(PricingRequest request) throws Exception {
                Map<String, Object> config = context.config();
                String mode = String.valueOf(config.getOrDefault("mode", "normal"));
                String configuredCurrency = String.valueOf(config.getOrDefault("currency", ""));
                double promptRate = number(config, "promptPerMillion", 2.0);
                double completionRate = number(config, "completionPerMillion", 6.0);
                if ("throw".equals(mode)) {
                    throw new IllegalStateException("fixture pricing failure");
                }
                if ("slow".equals(mode)) {
                    Thread.sleep(2500);
                }
                double prompt = value(request.promptTokens()) / 1_000_000.0 * promptRate;
                double completion = value(request.completionTokens()) / 1_000_000.0 * completionRate;
                String currency = configuredCurrency.isBlank() ? request.currency() : configuredCurrency;
                return new PricingQuote(currency, prompt, completion, prompt + completion, "fixture pricing " + mode);
            }
        });
    }

    private static double number(Map<String, Object> config, String key, double fallback) {
        Object value = config.get(key);
        return value instanceof Number number ? number.doubleValue() : fallback;
    }

    private static long value(Long value) {
        return value == null ? 0L : value;
    }

    @Override
    public void stop() {
    }
}
