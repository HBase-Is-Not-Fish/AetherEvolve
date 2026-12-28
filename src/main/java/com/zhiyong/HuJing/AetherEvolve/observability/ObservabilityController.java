package com.zhiyong.HuJing.AetherEvolve.observability;

import java.util.Map;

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

    public ObservabilityController(ObservabilityService observability) {
        this.observability = observability;
    }

    @GetMapping("/overview")
    public Map<String, Object> overview(@RequestParam(value = "mode", required = false, defaultValue = "light") String mode) {
        return observability.snapshot(mode);
    }
}
