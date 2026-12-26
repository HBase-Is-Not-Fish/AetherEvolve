package com.zhiyong.HuJing.AetherEvolve;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@RestController
@RequestMapping("/api/v1")
public class VersionController {

    private final WorkRoot workRoot;

    public VersionController(WorkRoot workRoot) {
        this.workRoot = workRoot;
    }

    @GetMapping("/version")
    public Map<String, Object> version() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("name", "AetherEvolve");
        body.put("coreVersion", "0.0.0.0");
        body.put("jdk", System.getProperty("java.version"));
        body.put("os", System.getProperty("os.name"));
        return body;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("status", "UP");
        body.put("workRoot", workRoot.path().toString());
        body.put("uptimeMs", java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime());
        return body;
    }
}
