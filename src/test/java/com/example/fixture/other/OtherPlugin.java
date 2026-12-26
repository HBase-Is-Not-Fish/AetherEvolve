package com.example.fixture.other;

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
public class OtherPlugin implements TaiyanPlugin {
    private PluginContext context;

    @Override
    public void start(PluginContext context) {
        this.context = context;
        context.register(new ToolProvider() {
            @Override
            public ToolDescriptor descriptor() {
                return new ToolDescriptor("fixture.other", "Other fixture tool", Map.of("type", "object"), ToolKind.read, 5000, 15000, true);
            }

            @Override
            public ToolResult invoke(ToolInvocation invocation, CancellationToken cancellation) {
                return ToolResult.succeeded(Map.of("other", "ok", "version", context.pluginVersion()));
            }
        });
    }

    @Override
    public void stop() {
    }
}
