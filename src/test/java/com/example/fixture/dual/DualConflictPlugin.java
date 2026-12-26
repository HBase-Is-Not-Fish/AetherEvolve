package com.example.fixture.dual;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.CancellationToken;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PluginContext;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.TaiyanPlugin;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolInvocation;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolKind;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolResult;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public class DualConflictPlugin implements TaiyanPlugin {
    @Override
    public void start(PluginContext context) {
        context.register(new FixtureProvider("fixture.dual-only"));
        context.register(new FixtureProvider("fixture.echo"));
    }

    @Override
    public void stop() {
    }

    private static final class FixtureProvider implements ToolProvider {
        private final String name;

        private FixtureProvider(String name) {
            this.name = name;
        }

        @Override
        public ToolDescriptor descriptor() {
            return new ToolDescriptor(name, "Dual fixture tool", Map.of("type", "object"), ToolKind.read, 5000, 15000, true);
        }

        @Override
        public ToolResult invoke(ToolInvocation invocation, CancellationToken cancellation) {
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("name", name);
            output.put("invoked", true);
            return ToolResult.succeeded(output);
        }
    }
}
