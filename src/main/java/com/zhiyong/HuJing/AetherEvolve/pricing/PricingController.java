package com.zhiyong.HuJing.AetherEvolve.pricing;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated built-in price-table management. Plugin policy selection stays in the plugin host.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@RestController
@RequestMapping("/api/v1/pricing")
public class PricingController {
    private final PricingService pricing;
    private final PricingTableStore tables;

    public PricingController(PricingService pricing, PricingTableStore tables) {
        this.pricing = pricing;
        this.tables = tables;
    }

    @GetMapping
    public Map<String, Object> get() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.putAll(pricing.describe());
        return response;
    }

    @PutMapping
    public Map<String, Object> update(@RequestBody Map<String, Object> body) {
        tables.update(body);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.putAll(pricing.describe());
        return response;
    }
}
