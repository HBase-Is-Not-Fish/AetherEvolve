package com.zhiyong.HuJing.AetherEvolve.observability;

import java.util.Map;

import com.zhiyong.HuJing.AetherEvolve.ledger.TokenAnalyticsService;
import com.zhiyong.HuJing.AetherEvolve.ledger.TokenFilter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-27
 */
@RestController
@RequestMapping("/api/v1/observability")
public class ObservabilityController {
    private final ObservabilityService observability;
    private final TokenAnalyticsService tokens;

    public ObservabilityController(ObservabilityService observability, TokenAnalyticsService tokens) {
        this.observability = observability;
        this.tokens = tokens;
    }

    @GetMapping("/overview")
    public Map<String, Object> overview(@RequestParam(value = "mode", required = false, defaultValue = "light") String mode) {
        return observability.snapshot(mode);
    }

    @GetMapping("/tokens")
    public Map<String, Object> tokens(@RequestParam(value = "granularity", required = false, defaultValue = "hour") String granularity,
                                      @RequestParam(value = "limit", required = false) Integer limit,
                                      @RequestParam(value = "providerId", required = false) String providerId,
                                      @RequestParam(value = "model", required = false) String model,
                                      @RequestParam(value = "taskId", required = false) String taskId,
                                      @RequestParam(value = "sessionId", required = false) String sessionId,
                                      @RequestParam(value = "feature", required = false) String feature,
                                      @RequestParam(value = "caller", required = false) String caller) {
        return tokens.analytics(granularity, limit, new TokenFilter(providerId, model, taskId, sessionId, feature, caller), null);
    }
}
