package com.zhiyong.HuJing.AetherEvolve.plugin;

import java.util.Map;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@RestController
@RequestMapping("/api/v1/plugins")
public class PluginController {
    private final PluginManager plugins;

    public PluginController(PluginManager plugins) {
        this.plugins = plugins;
    }

    @GetMapping
    public Map<String, Object> list() {
        return plugins.describe();
    }

    @PostMapping("/refresh")
    public Map<String, Object> refresh() {
        return plugins.refresh();
    }

    @PostMapping("/{id}/versions/{version}/enable")
    public Map<String, Object> enable(@PathVariable String id, @PathVariable String version,
                                      @RequestBody(required = false) Map<String, Object> body) {
        return plugins.enable(id, version, body);
    }

    @PostMapping("/{id}/disable")
    public Map<String, Object> disable(@PathVariable String id) {
        return plugins.disable(id);
    }

    @DeleteMapping("/{id}/versions/{version}")
    public Map<String, Object> uninstall(@PathVariable String id, @PathVariable String version) {
        return plugins.uninstall(id, version);
    }
}
