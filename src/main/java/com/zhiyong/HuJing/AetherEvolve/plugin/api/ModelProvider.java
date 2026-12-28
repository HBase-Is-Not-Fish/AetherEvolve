package com.zhiyong.HuJing.AetherEvolve.plugin.api;

/**
 * A model-source slot. Third-party plugins may register providers for their own cloud/vendor protocols.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public interface ModelProvider {
    ModelProviderDescriptor descriptor();

    ModelResponse invoke(ModelRequest request, ModelStreamListener listener, CancellationToken cancellation) throws Exception;
}
