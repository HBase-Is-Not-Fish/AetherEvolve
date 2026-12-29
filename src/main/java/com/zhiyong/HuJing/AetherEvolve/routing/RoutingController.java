package com.zhiyong.HuJing.AetherEvolve.routing;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated read/update of the built-in complexity routing parameters. Plugin activation stays in the plugin host.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
@RestController
@RequestMapping("/api/v1/routing")
public class RoutingController {
    private final ModelRoutingService routing;
    private final BuiltinRoutingConfigStore config;

    public RoutingController(ModelRoutingService routing, BuiltinRoutingConfigStore config) {
        this.routing = routing;
        this.config = config;
    }

    @GetMapping
    public Map<String, Object> get() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.putAll(routing.describe());
        return response;
    }

    @PutMapping
    public Map<String, Object> update(@RequestBody Map<String, Object> body) {
        config.update(body);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.putAll(routing.describe());
        return response;
    }
}
