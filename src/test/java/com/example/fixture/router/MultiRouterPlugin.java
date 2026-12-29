package com.example.fixture.router;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteCandidate;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteDecision;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteRequest;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouter;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouterDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PluginContext;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.TaiyanPlugin;

/**
 * Fixture proving one plugin may register at most one ModelRouter.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public class MultiRouterPlugin implements TaiyanPlugin {
    @Override
    public void start(PluginContext context) {
        for (String name : new String[]{"fixture.router.one", "fixture.router.two"}) {
            context.register(new ModelRouter() {
                @Override
                public ModelRouterDescriptor descriptor() {
                    return new ModelRouterDescriptor(name, "Fixture " + name, "invalid multi-router fixture");
                }

                @Override
                public ModelRouteDecision route(ModelRouteRequest request) {
                    ModelRouteCandidate fallback = request.defaultTarget();
                    return new ModelRouteDecision(fallback.providerId(), fallback.model(), "never enabled");
                }
            });
        }
    }

    @Override
    public void stop() {
    }
}
