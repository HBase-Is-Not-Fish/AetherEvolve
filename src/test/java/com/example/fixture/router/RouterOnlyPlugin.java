package com.example.fixture.router;

import java.util.Map;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteCandidate;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteDecision;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteRequest;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouter;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouterDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PluginContext;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.TaiyanPlugin;

/**
 * Fixture for the single-active ModelRouter slot, including controlled failure modes.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public class RouterOnlyPlugin implements TaiyanPlugin {
    @Override
    public void start(PluginContext context) {
        context.register(new ModelRouter() {
            @Override
            public ModelRouterDescriptor descriptor() {
                return new ModelRouterDescriptor("fixture.router", "Fixture Router", "integration fixture");
            }

            @Override
            public ModelRouteDecision route(ModelRouteRequest request) throws Exception {
                Map<String, Object> config = context.config();
                String mode = String.valueOf(config.getOrDefault("mode", "normal"));
                if ("throw".equals(mode)) {
                    throw new IllegalStateException("fixture router failure");
                }
                if ("slow".equals(mode)) {
                    Thread.sleep(2500);
                }
                if ("null".equals(mode)) {
                    return null;
                }
                if ("invalid".equals(mode)) {
                    return new ModelRouteDecision("missing-provider", "missing-model", "fixture invalid target");
                }
                if ("echo".equals(mode)) {
                    ModelRouteCandidate fallback = request.defaultTarget();
                    return new ModelRouteDecision(fallback.providerId(), fallback.model(),
                            "shape:messages=" + request.messageCount() + " images=" + request.imageCount()
                                    + " chars=" + request.textChars() + " tools=" + request.hasTools()
                                    + " complexity=" + request.complexity()
                                    + " candidates=" + request.candidates().size()
                                    + " requestedProvider=" + request.requestedProviderId()
                                    + " requestedModel=" + request.requestedModel()
                                    + " default=" + fallback.providerId() + "/" + fallback.model());
                }
                String providerId = String.valueOf(config.getOrDefault("targetProviderId", ""));
                String model = String.valueOf(config.getOrDefault("targetModel", ""));
                String reason = String.valueOf(config.getOrDefault("reason", "fixture router chose target"));
                for (ModelRouteCandidate candidate : request.candidates()) {
                    if (candidate.providerId().equals(providerId) && candidate.model().equals(model)) {
                        return new ModelRouteDecision(candidate.providerId(), candidate.model(), reason);
                    }
                }
                ModelRouteCandidate fallback = request.defaultTarget();
                return new ModelRouteDecision(fallback.providerId(), fallback.model(), "fixture: target unavailable");
            }
        });
    }

    @Override
    public void stop() {
    }
}
