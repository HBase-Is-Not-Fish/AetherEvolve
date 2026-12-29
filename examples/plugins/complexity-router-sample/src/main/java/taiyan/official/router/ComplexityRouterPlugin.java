package taiyan.official.router;

import java.util.Map;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteCandidate;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteDecision;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteRequest;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouter;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouterDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PluginContext;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.TaiyanPlugin;

/**
 * Official reference ModelRouter. It reads the host's deterministic complexity hint and each candidate's
 * user-registered 1..10 costStars/performanceStars: simple requests choose the cheapest candidate, complex requests
 * choose the strongest candidate; ties prefer higher performance/lower cost, then the caller's default target, then
 * candidate order. This works for one source with several models or many sources. mode=throw demonstrates that a
 * failing router plugin falls back to the built-in complexity router instead of a random target.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public class ComplexityRouterPlugin implements TaiyanPlugin {
    @Override
    public void start(PluginContext context) {
        context.register(new ModelRouter() {
            @Override
            public ModelRouterDescriptor descriptor() {
                return new ModelRouterDescriptor("complexity-router", "Complexity Router Sample",
                        "official reference: simple -> cheapest costStars, complex -> strongest performanceStars");
            }

            @Override
            public ModelRouteDecision route(ModelRouteRequest request) {
                // Read the current config snapshot on every call so same-version hot config applies.
                Map<String, Object> config = context.config();
                String mode = String.valueOf(config.getOrDefault("mode", "normal"));
                if ("throw".equals(mode)) {
                    throw new IllegalStateException("intentional router failure from complexity-router sample");
                }
                boolean simple = "simple".equals(request.complexity());
                ModelRouteCandidate fallback = request.defaultTarget();
                ModelRouteCandidate best = null;
                for (ModelRouteCandidate candidate : request.candidates()) {
                    if (best == null || better(candidate, best, simple, fallback)) {
                        best = candidate;
                    }
                }
                if (best == null) {
                    best = fallback;
                }
                if (best.providerId().equals(fallback.providerId()) && best.model().equals(fallback.model())) {
                    return keep(fallback, "complexity-router: keep-default " + request.complexity() + " target "
                            + fallback.providerId() + "/" + fallback.model());
                }
                return new ModelRouteDecision(best.providerId(), best.model(),
                        "complexity-router: " + request.complexity() + " -> " + best.providerId() + "/" + best.model()
                                + (simple
                                ? " (cheapest costStars=" + best.costStars() + ", performanceStars=" + best.performanceStars() + ")"
                                : " (strongest performanceStars=" + best.performanceStars() + ", costStars=" + best.costStars() + ")"));
            }
        });
    }

    private static boolean better(ModelRouteCandidate candidate, ModelRouteCandidate current, boolean simple,
                                  ModelRouteCandidate fallback) {
        if (simple) {
            int cost = Integer.compare(candidate.costStars(), current.costStars());
            if (cost != 0) {
                return cost < 0;
            }
            int performance = Integer.compare(current.performanceStars(), candidate.performanceStars());
            if (performance != 0) {
                return performance < 0;
            }
        } else {
            int performance = Integer.compare(current.performanceStars(), candidate.performanceStars());
            if (performance != 0) {
                return performance < 0;
            }
            int cost = Integer.compare(candidate.costStars(), current.costStars());
            if (cost != 0) {
                return cost < 0;
            }
        }
        boolean candidateDefault = candidate.providerId().equals(fallback.providerId()) && candidate.model().equals(fallback.model());
        boolean currentDefault = current.providerId().equals(fallback.providerId()) && current.model().equals(fallback.model());
        if (candidateDefault != currentDefault) {
            return candidateDefault;
        }
        return false;
    }

    private static ModelRouteDecision keep(ModelRouteCandidate target, String reason) {
        return new ModelRouteDecision(target.providerId(), target.model(), reason);
    }

    @Override
    public void stop() {
    }
}
