package com.example.fixture.echo;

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
import com.zhiyong.HuJing.AetherEvolve.plugin.api.UsageReport;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public class EchoPlugin implements TaiyanPlugin {
    private PluginContext context;

    @Override
    public void start(PluginContext context) {
        this.context = context;
        String mode = String.valueOf(context.config().getOrDefault("mode", "normal"));
        context.logger().info("fixture echo starting mode=" + mode);
        if ("fail-start".equals(mode)) {
            throw new IllegalStateException("fixture start failure");
        }
        context.register(new ToolProvider() {
            @Override
            public ToolDescriptor descriptor() {
                Map<String, Object> properties = new LinkedHashMap<>();
                properties.put("message", Map.of("type", "string"));
                return new ToolDescriptor("fixture.echo", "Echo fixture tool", Map.of("type", "object", "properties", properties, "required", List.of("message")),
                        ToolKind.read, 5000, 15000, true);
            }

            @Override
            public ToolResult invoke(ToolInvocation invocation, CancellationToken cancellation) throws Exception {
                String mode = String.valueOf(context.config().getOrDefault("mode", "normal"));
                String prefix = String.valueOf(context.config().getOrDefault("prefix", "echo:"));
                context.logger().info("fixture echo invoke call=" + invocation.toolCallId() + " mode=" + mode);
                context.usage().report(new UsageReport("fixture", "none", 1L, 1L, "tokens", false));
                if ("throw".equals(mode)) {
                    throw new IllegalStateException("fixture invoke failure");
                }
                if ("slow".equals(mode)) {
                    Number delay = context.config().get("delayMs") instanceof Number number ? number : 2000;
                    long deadline = System.currentTimeMillis() + delay.longValue();
                    while (System.currentTimeMillis() < deadline) {
                        if (cancellation.isCancellationRequested()) {
                            return ToolResult.canceled();
                        }
                        try {
                            Thread.sleep(20);
                        } catch (InterruptedException exception) {
                            if (cancellation.isCancellationRequested()) {
                                return ToolResult.canceled();
                            }
                            throw exception;
                        }
                    }
                }
                Map<String, Object> output = new LinkedHashMap<>();
                output.put("version", context.pluginVersion());
                output.put("prefix", prefix);
                output.put("message", prefix + invocation.arguments().get("message"));
                output.put("mode", mode);
                return ToolResult.succeeded(output);
            }
        });
    }

    @Override
    public void stop() {
        if (context != null) {
            context.logger().info("fixture echo stopping");
        }
    }
}
