package com.zhiyong.HuJing.AetherEvolve.routing;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteCandidate;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteDecision;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteRequest;

/**
 * Built-in default complexity router plus the single-active ModelRouter slot.
 *
 * <p>The built-in router is always available: it deterministically picks the cheapest candidate (lowest costStars)
 * for simple requests and the strongest candidate (highest performanceStars) for complex requests, even when only
 * one LLM source exists. Ratings live on each model's preferences (1..10 stars, user-editable), so no model name is
 * hard-coded. Ties prefer the higher performance / lower cost, then the caller's default target, then candidate order.
 * The caller's requested target stays the default/fallback preference. An active plugin replaces that built-in policy; any plugin
 * failure (exception, timeout, null or unknown target) falls back to the built-in decision, never to a random target.
 * The service only chooses a target: it never invokes a model, writes a ledger row or retries an upstream failure.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
@Service
public class ModelRoutingService {
    private static final Logger log = LoggerFactory.getLogger(ModelRoutingService.class);
    public static final String BUILTIN_ROUTER = "builtin:complexity";
    public static final String BUILTIN_FALLBACK = "builtin:single-source";
    private final ModelRouterRegistry registry;
    private final BuiltinRoutingConfigStore configStore;
    private final long pluginTimeoutMs;
    private final ExecutorService executor = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("aether-router-", 0).factory());

    public ModelRoutingService(ModelRouterRegistry registry, BuiltinRoutingConfigStore configStore,
                               @Value("${aether.routing.plugin-timeout-ms:1000}") long pluginTimeoutMs) {
        this.registry = registry;
        this.configStore = configStore;
        this.pluginTimeoutMs = pluginTimeoutMs > 0 ? pluginTimeoutMs : 1000;
    }

    /**
     * status is direct (no policy changed the default; built-in disabled or tier unavailable), unchanged (policy
     * evaluated and kept the default target), routed (policy chose another target) or fallback (plugin failed and the
     * built-in decision was used instead).
     */
    public record RouteResult(ModelRouteCandidate selected, String status, String routerSource, String reason,
                              String fallbackReason) {
    }

    private record BuiltinSelection(ModelRouteCandidate selected, String status, String router, String reason) {
    }

    public RouteResult decide(ModelRouteRequest request) {
        BuiltinSelection builtin = builtin(request);
        ModelRouterRegistry.Entry active = registry.active();
        if (active == null) {
            log.info("model.route.decided callId={} router={} status={} requestedProvider={} requestedModel={} defaultTarget={} selectedTarget={} complexity={} reason={}",
                    request.callId(), builtin.router(), builtin.status(), String.valueOf(request.requestedProviderId()),
                    request.requestedModel(), target(request.defaultTarget()), target(builtin.selected()),
                    request.complexity(), String.valueOf(builtin.reason()));
            return new RouteResult(builtin.selected(), builtin.status(), builtin.router(), builtin.reason(), null);
        }
        String source = active.source();
        ModelRouteDecision decision;
        Future<ModelRouteDecision> future = null;
        try {
            future = executor.submit(() -> active.router().route(request));
            decision = future.get(pluginTimeoutMs, TimeUnit.MILLISECONDS);
            if (decision == null) {
                throw new IllegalStateException("plugin returned null decision");
            }
        } catch (TimeoutException exception) {
            if (future != null) {
                future.cancel(true);
            }
            return fallback(request, source, "plugin timeout", builtin);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return fallback(request, source, "plugin interrupted", builtin);
        } catch (ExecutionException exception) {
            return fallback(request, source, messageOf(exception.getCause()), builtin);
        } catch (Exception exception) {
            return fallback(request, source, messageOf(exception), builtin);
        }
        ModelRouteCandidate selected = findCandidate(request.candidates(), decision.providerId(), decision.model());
        if (selected == null) {
            return fallback(request, source,
                    "router selected unavailable target: " + decision.providerId() + "/" + decision.model(), builtin);
        }
        boolean sameAsDefault = sameTarget(selected, request.defaultTarget());
        String status = sameAsDefault ? "unchanged" : "routed";
        log.info("model.route.decided callId={} router={} status={} requestedProvider={} requestedModel={} defaultTarget={} selectedTarget={} complexity={} reason={}",
                request.callId(), source, status, String.valueOf(request.requestedProviderId()), request.requestedModel(),
                target(request.defaultTarget()), target(selected), request.complexity(), String.valueOf(decision.reason()));
        return new RouteResult(selected, status, source, decision.reason(), null);
    }

    /**
     * Used when a plugin-selected target unexpectedly cannot be resolved by the host: fall back to the built-in
     * decision and record the plugin failure reason.
     */
    public RouteResult fallback(ModelRouteRequest request, String routerSource, String fallbackReason) {
        return fallback(request, routerSource, fallbackReason, builtin(request));
    }

    private RouteResult fallback(ModelRouteRequest request, String routerSource, String fallbackReason,
                                 BuiltinSelection builtin) {
        String clean = clean(fallbackReason, 200);
        log.warn("model.route.fallback callId={} router={} requestedProvider={} requestedModel={} defaultTarget={} fallbackTarget={} complexity={} fallbackReason={} builtinReason={}",
                request.callId(), routerSource, String.valueOf(request.requestedProviderId()), request.requestedModel(),
                target(request.defaultTarget()), target(builtin.selected()), request.complexity(), clean,
                String.valueOf(builtin.reason()));
        return new RouteResult(builtin.selected(), "fallback", routerSource, builtin.reason(), clean);
    }

    /**
     * Built-in default decision. Applicable when the configured provider exposes the desired tier model; otherwise
     * the caller's default target is kept unchanged (never a random or cross-provider improvisation).
     */
    private BuiltinSelection builtin(ModelRouteRequest request) {
        BuiltinRoutingConfig config = configStore.current();
        ModelRouteCandidate fallback = request.defaultTarget();
        if (!config.enabled()) {
            return new BuiltinSelection(fallback, "direct", BUILTIN_FALLBACK, null);
        }
        boolean simple = "simple".equals(request.complexity());
        ModelRouteCandidate best = null;
        for (ModelRouteCandidate candidate : request.candidates()) {
            if (best == null || better(candidate, best, simple, fallback)) {
                best = candidate;
            }
        }
        if (best == null) {
            best = fallback;
        }
        boolean changed = !sameTarget(best, fallback);
        String reason = "builtin-complexity: " + request.complexity() + " -> " + target(best)
                + (simple
                ? " (cheapest costStars=" + best.costStars() + ", performanceStars=" + best.performanceStars() + ")"
                : " (strongest performanceStars=" + best.performanceStars() + ", costStars=" + best.costStars() + ")");
        return new BuiltinSelection(best, changed ? "routed" : "unchanged", BUILTIN_ROUTER, reason);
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
        boolean candidateDefault = sameTarget(candidate, fallback);
        boolean currentDefault = sameTarget(current, fallback);
        if (candidateDefault != currentDefault) {
            return candidateDefault;
        }
        return false;
    }

    public Map<String, Object> describe() {
        BuiltinRoutingConfig config = configStore.current();
        Map<String, Object> builtin = new LinkedHashMap<>();
        builtin.put("name", config.enabled() ? BUILTIN_ROUTER : BUILTIN_FALLBACK);
        builtin.put("displayName", "内置复杂度路由");
        builtin.put("description", "按请求复杂度从全部候选中确定性选择：简单请求取成本星最低的模型，复杂请求取性能星最高的模型；星级来自模型偏好（1-10星，用户可编辑）；并列时偏好默认目标；不依赖插件。");
        builtin.putAll(configStore.view());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("builtinRouter", builtin);
        result.put("activePluginRouter", registry.describe());
        result.put("pluginTimeoutMs", pluginTimeoutMs);
        result.put("notes", List.of(
                "路由是可选的 Auto 模式：请求 routing=auto（聊天页选择 Auto）才执行内置复杂度路由或 active 插件；省略 routing 或 routing=locked（聊天页手选具体模型）即锁定该模型，不走任何路由。",
                "内置路由从全部候选（启用配置源中已拉取清单的模型）按星级选择：简单取成本星最低（并列看性能星更高），复杂取性能星最高（并列看成本星更低），再并列偏好默认目标与候选顺序；成本/性能星在模型编辑中登记（1-10星）。",
                "复杂度是确定性启发式（工具、图片、文本总字符、消息数、复杂意图关键词），不是语义分类器；阈值/关键词可通过 PUT /api/v1/routing 热更新。",
                "ModelRouter 是单 active 排他槽；启用后由插件替代内置策略，插件异常、超时或非法目标时回退到内置复杂度决策，不让模型调用失败。",
                "路由只决定最终 provider/model；实际调用的日志、调用记录、Token 账本、计价与 O0 事件均按最终目标归属；插件只收到形状元数据与复杂度提示，不接收提示词正文、图片 data URL、工具参数或 SK。",
                "0.0.6.0 不因被路由目标的上游失败而自动改投/重试，也不维护跨请求熔断状态；路由机制只是样板，用户可锁模型或用自定义插件替换内置策略。"));
        return result;
    }

    @PreDestroy
    public void close() {
        executor.shutdownNow();
    }

    private static boolean sameTarget(ModelRouteCandidate left, ModelRouteCandidate right) {
        return left.providerId().equals(right.providerId()) && left.model().equals(right.model());
    }

    private static ModelRouteCandidate findCandidate(List<ModelRouteCandidate> candidates, String providerId, String model) {
        for (ModelRouteCandidate candidate : candidates) {
            if (candidate.providerId().equals(providerId) && candidate.model().equals(model)) {
                return candidate;
            }
        }
        return null;
    }

    private static String target(ModelRouteCandidate candidate) {
        return candidate.providerId() + "/" + candidate.model();
    }

    private static String messageOf(Throwable throwable) {
        if (throwable == null) {
            return "unknown router failure";
        }
        String message = throwable.getMessage();
        if (message == null || message.isBlank()) {
            message = throwable.getClass().getSimpleName();
        }
        return clean(message, 200);
    }

    private static String clean(String message, int max) {
        String value = message == null ? "" : message.replace('\n', ' ').replace('\r', ' ').trim();
        return value.length() > max ? value.substring(0, max) : value;
    }
}
