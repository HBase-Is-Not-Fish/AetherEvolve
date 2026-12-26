package com.zhiyong.HuJing.AetherEvolve;

import java.util.LinkedHashMap;
import java.util.Map;
import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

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
    private final HostBootInfo hostBootInfo;

    public VersionController(WorkRoot workRoot, HostBootInfo hostBootInfo) {
        this.workRoot = workRoot;
        this.hostBootInfo = hostBootInfo;
    }

    @GetMapping("/version")
    public Map<String, Object> version() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("name", "AetherEvolve");
        body.put("coreVersion", CoreVersion.VERSION);
        body.put("jdk", System.getProperty("java.version"));
        body.put("os", System.getProperty("os.name"));
        return body;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();
        long startedAt = ManagementFactory.getRuntimeMXBean().getStartTime();
        body.put("ok", true);
        body.put("status", "UP");
        body.put("workRoot", workRoot.path().toString());
        body.put("os", System.getProperty("os.name"));
        body.put("uptimeMs", uptimeMs);
        body.put("startedAt", Instant.ofEpochMilli(startedAt).toString());
        Long bootTime = hostBootInfo.bootTimeMillis();
        if (bootTime != null && bootTime <= now && now - bootTime < TimeUnit.DAYS.toMillis(3650)) {
            body.put("serverBootAt", Instant.ofEpochMilli(bootTime).toString());
            body.put("serverUptimeMs", now - bootTime);
        } else {
            body.put("serverBootAt", null);
            body.put("serverUptimeMs", null);
        }
        return body;
    }
}
