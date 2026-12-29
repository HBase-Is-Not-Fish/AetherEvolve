package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * A single-active model routing strategy. The router only chooses a target from host-provided candidates;
 * the host performs the actual call, token accounting, pricing and execution-event recording.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
public interface ModelRouter {
    ModelRouterDescriptor descriptor();

    ModelRouteDecision route(ModelRouteRequest request) throws Exception;
}
