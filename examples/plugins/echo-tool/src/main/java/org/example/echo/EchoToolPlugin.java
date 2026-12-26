package org.example.echo;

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
public class EchoToolPlugin implements TaiyanPlugin {
    private PluginContext context;

    @Override
    public void start(PluginContext context) {
        this.context = context;
        context.register(new ToolProvider() {
            @Override
            public ToolDescriptor descriptor() {
                Map<String, Object> properties = new LinkedHashMap<>();
                properties.put("message", Map.of("type", "string"));
                return new ToolDescriptor(
                        "example.echo",
                        "Return the message with the configured prefix",
                        Map.of("type", "object", "properties", properties, "required", List.of("message")),
                        ToolKind.read,
                        5000,
                        30000,
                        true);
            }

            @Override
            public ToolResult invoke(ToolInvocation invocation, CancellationToken cancellation) {
                cancellation.throwIfCancelled();
                String prefix = String.valueOf(context.config().getOrDefault("prefix", "echo:"));
                String message = String.valueOf(invocation.arguments().get("message"));
                context.logger().info("example.echo invoked toolCallId=" + invocation.toolCallId());
                Map<String, Object> output = new LinkedHashMap<>();
                output.put("pluginVersion", context.pluginVersion());
                output.put("prefix", prefix);
                output.put("message", prefix + message);
                return ToolResult.succeeded(output);
            }
        });
    }

    @Override
    public void stop() {
        if (context != null) {
            context.logger().info("example.echo stopped");
        }
    }
}
