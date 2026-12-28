package com.example.fixture.model;

import java.util.List;
import java.util.Map;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.CancellationToken;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelChoice;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProviderDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRequest;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelResponse;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelStreamListener;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelUsage;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PluginContext;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.TaiyanPlugin;

/**
 * Fixture proving a plugin can fill the ModelProvider slot without registering a ToolProvider.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public class ModelOnlyPlugin implements TaiyanPlugin {
    @Override
    public void start(PluginContext context) {
        context.register(new ModelProvider() {
            @Override
            public ModelProviderDescriptor descriptor() {
                return new ModelProviderDescriptor("fixture.model", "Fixture Model", "openai-completions", "model-slot fixture");
            }

            @Override
            public ModelResponse invoke(ModelRequest request, ModelStreamListener listener, CancellationToken cancellation) {
                if (cancellation != null) {
                    cancellation.throwIfCancelled();
                }
                String input = "";
                if (!request.messages().isEmpty()) {
                    Object content = request.messages().get(request.messages().size() - 1).get("content");
                    input = String.valueOf(content);
                }
                String content = "model:" + input;
                if (request.stream()) {
                    listener.onTextDelta(content);
                }
                return new ModelResponse("fixture-response", request.model(), "fixture.model",
                        List.of(new ModelChoice(0, "assistant", content, null, "stop", List.of())),
                        new ModelUsage(3L, 2L, 5L, 0L, 0L));
            }
        });
    }

    @Override
    public void stop() {
    }
}
