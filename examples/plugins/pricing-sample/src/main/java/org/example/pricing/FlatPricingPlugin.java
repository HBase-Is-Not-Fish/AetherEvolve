package org.example.pricing;

import java.util.Map;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.PluginContext;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingPolicy;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingPolicyDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingQuote;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingRequest;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.TaiyanPlugin;

/**
 * Minimal PricingPolicy reference plugin: one flat per-million price, with an intentional throw mode.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public class FlatPricingPlugin implements TaiyanPlugin {
    @Override
    public void start(PluginContext context) {
        context.register(new PricingPolicy() {
            @Override
            public PricingPolicyDescriptor descriptor() {
                return new PricingPolicyDescriptor("flat-pricing", "Flat Pricing Sample",
                        "reference: flat per-million prices for prompt/completion tokens");
            }

            @Override
            public PricingQuote quote(PricingRequest request) {
                // Read the current config snapshot on every quote so same-version hot config applies.
                Map<String, Object> config = context.config();
                boolean fail = "throw".equals(String.valueOf(config.getOrDefault("mode", "normal")));
                double promptRate = number(config, "promptPerMillion", 0.5);
                double completionRate = number(config, "completionPerMillion", 1.5);
                if (fail) {
                    throw new IllegalStateException("intentional pricing failure from flat-pricing sample");
                }
                if (request.promptTokens() == null || request.completionTokens() == null) {
                    throw new IllegalArgumentException("prompt and completion tokens are required for flat pricing");
                }
                double prompt = round(request.promptTokens() / 1_000_000.0 * promptRate);
                double completion = round(request.completionTokens() / 1_000_000.0 * completionRate);
                return new PricingQuote(request.currency(), prompt, completion, round(prompt + completion),
                        "flat sample: prompt " + promptRate + "/M, completion " + completionRate + "/M");
            }
        });
    }

    private static double number(Map<String, Object> config, String key, double fallback) {
        Object value = config.get(key);
        return value instanceof Number number ? number.doubleValue() : fallback;
    }

    private static double round(double value) {
        return Math.round(value * 1_000_000_000_000.0) / 1_000_000_000_000.0;
    }

    @Override
    public void stop() {
    }
}
