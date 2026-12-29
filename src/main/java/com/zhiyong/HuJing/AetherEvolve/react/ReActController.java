package com.zhiyong.HuJing.AetherEvolve.react;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated HTTP surface for the minimal ReAct runner.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-30
 */
@RestController
@RequestMapping("/api/v1/react")
public class ReActController {
    private final ReActService runs;

    public ReActController(ReActService runs) {
        this.runs = runs;
    }

    @PostMapping("/runs")
    public Map<String, Object> create(@RequestBody Map<String, Object> body) {
        return envelope(runs.createRun(body));
    }

    @GetMapping("/runs")
    public Map<String, Object> list(@RequestParam(value = "limit", required = false, defaultValue = "50") int limit) {
        return runs.listRuns(limit);
    }

    @GetMapping("/runs/{runId}")
    public Map<String, Object> get(@PathVariable String runId) {
        return envelope(runs.view(runId));
    }

    @PostMapping("/runs/{runId}/pause")
    public Map<String, Object> pause(@PathVariable String runId) {
        return envelope(runs.pauseRun(runId));
    }

    @PostMapping("/runs/{runId}/resume")
    public Map<String, Object> resume(@PathVariable String runId) {
        return envelope(runs.resumeRun(runId));
    }

    @PostMapping("/runs/{runId}/cancel")
    public Map<String, Object> cancel(@PathVariable String runId) {
        return envelope(runs.cancelRun(runId));
    }

    private static Map<String, Object> envelope(Map<String, Object> run) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("run", run);
        return response;
    }
}
