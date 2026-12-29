package com.zhiyong.HuJing.AetherEvolve.plugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.PluginContext;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PluginLogger;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.Registration;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouter;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingPolicy;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.UsageReport;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.UsageReporter;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
final class PluginContextImpl implements PluginContext {
    private static final Logger LOG = LoggerFactory.getLogger(PluginContextImpl.class);
    private final String pluginId;
    private final String pluginVersion;
    private final ExecutorService executor;
    private final PluginLogger logger;
    private final UsageReporter usage;
    private final List<RegistrationImpl> registrations = new CopyOnWriteArrayList<>();
    private final List<ModelRegistrationImpl> modelRegistrations = new CopyOnWriteArrayList<>();
    private final List<PricingRegistrationImpl> pricingRegistrations = new CopyOnWriteArrayList<>();
    private final List<RouterRegistrationImpl> routerRegistrations = new CopyOnWriteArrayList<>();
    private volatile Map<String, Object> config;
    private volatile boolean revoked;
    private volatile boolean committed;
    private volatile Consumer<ToolProvider> onLateClose;
    private volatile Consumer<ModelProvider> onLateModelClose;
    private volatile Consumer<PricingPolicy> onLatePricingClose;
    private volatile Consumer<ModelRouter> onLateRouterClose;

    PluginContextImpl(String pluginId, String pluginVersion, Map<String, Object> config) {
        this.pluginId = pluginId;
        this.pluginVersion = pluginVersion;
        this.config = new LinkedHashMap<>(config);
        this.executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("aether-plugin-" + pluginId + "-", 0).factory());
        this.logger = new PluginLogger() {
            @Override
            public void debug(String message) {
                LOG.debug("plugin[{}@{}] {}", pluginId, pluginVersion, message);
            }

            @Override
            public void info(String message) {
                LOG.info("plugin[{}@{}] {}", pluginId, pluginVersion, message);
            }

            @Override
            public void warn(String message) {
                LOG.warn("plugin[{}@{}] {}", pluginId, pluginVersion, message);
            }

            @Override
            public void error(String message) {
                LOG.error("plugin[{}@{}] {}", pluginId, pluginVersion, message);
            }
        };
        this.usage = report -> LOG.info("plugin.usage pluginId={} pluginVersion={} provider={} model={} inputTokens={} outputTokens={} unit={} estimated={}",
                pluginId, pluginVersion, report.provider(), report.model(), report.inputTokens(), report.outputTokens(), report.unit(), report.estimated());
    }

    @Override
    public String pluginId() {
        return pluginId;
    }

    @Override
    public String pluginVersion() {
        return pluginVersion;
    }

    @Override
    public Map<String, Object> config() {
        return Map.copyOf(config);
    }

    @Override
    public PluginLogger logger() {
        return logger;
    }

    @Override
    public UsageReporter usage() {
        return usage;
    }

    @Override
    public ExecutorService executor() {
        return executor;
    }

    @Override
    public Registration register(ToolProvider provider) {
        if (revoked) {
            throw new IllegalStateException("plugin context revoked");
        }
        if (provider == null) {
            throw new IllegalArgumentException("provider is null");
        }
        if (committed) {
            throw new IllegalStateException("late registration requires explicit host support");
        }
        RegistrationImpl registration = new RegistrationImpl(provider);
        registrations.add(registration);
        return registration;
    }

    @Override
    public Registration register(ModelProvider provider) {
        if (revoked) {
            throw new IllegalStateException("plugin context revoked");
        }
        if (provider == null) {
            throw new IllegalArgumentException("model provider is null");
        }
        if (committed) {
            throw new IllegalStateException("late registration requires explicit host support");
        }
        if (provider.descriptor() == null) {
            throw new IllegalArgumentException("model provider descriptor is null");
        }
        ModelRegistrationImpl registration = new ModelRegistrationImpl(provider);
        modelRegistrations.add(registration);
        return registration;
    }

    @Override
    public Registration register(PricingPolicy provider) {
        if (revoked) {
            throw new IllegalStateException("plugin context revoked");
        }
        if (provider == null) {
            throw new IllegalArgumentException("pricing policy is null");
        }
        if (committed) {
            throw new IllegalStateException("late registration requires explicit host support");
        }
        if (provider.descriptor() == null) {
            throw new IllegalArgumentException("pricing policy descriptor is null");
        }
        PricingRegistrationImpl registration = new PricingRegistrationImpl(provider);
        pricingRegistrations.add(registration);
        return registration;
    }

    @Override
    public Registration register(ModelRouter router) {
        if (revoked) {
            throw new IllegalStateException("plugin context revoked");
        }
        if (router == null) {
            throw new IllegalArgumentException("model router is null");
        }
        if (committed) {
            throw new IllegalStateException("late registration requires explicit host support");
        }
        if (router.descriptor() == null) {
            throw new IllegalArgumentException("model router descriptor is null");
        }
        RouterRegistrationImpl registration = new RouterRegistrationImpl(router);
        routerRegistrations.add(registration);
        return registration;
    }

    List<ToolProvider> activeProviders() {
        List<ToolProvider> result = new ArrayList<>();
        for (RegistrationImpl registration : registrations) {
            if (registration.active.get()) {
                result.add(registration.provider);
            }
        }
        return List.copyOf(result);
    }

    List<ModelProvider> activeModelProviders() {
        List<ModelProvider> result = new ArrayList<>();
        for (ModelRegistrationImpl registration : modelRegistrations) {
            if (registration.active.get()) {
                result.add(registration.provider);
            }
        }
        return List.copyOf(result);
    }

    List<PricingPolicy> activePricingPolicies() {
        List<PricingPolicy> result = new ArrayList<>();
        for (PricingRegistrationImpl registration : pricingRegistrations) {
            if (registration.active.get()) {
                result.add(registration.provider);
            }
        }
        return List.copyOf(result);
    }

    List<ModelRouter> activeModelRouters() {
        List<ModelRouter> result = new ArrayList<>();
        for (RouterRegistrationImpl registration : routerRegistrations) {
            if (registration.active.get()) {
                result.add(registration.router);
            }
        }
        return List.copyOf(result);
    }

    void commit(Consumer<ToolProvider> onLateClose, Consumer<ModelProvider> onLateModelClose,
                Consumer<PricingPolicy> onLatePricingClose, Consumer<ModelRouter> onLateRouterClose) {
        this.onLateClose = onLateClose;
        this.onLateModelClose = onLateModelClose;
        this.onLatePricingClose = onLatePricingClose;
        this.onLateRouterClose = onLateRouterClose;
        this.committed = true;
    }

    void updateConfig(Map<String, Object> newConfig) {
        this.config = new LinkedHashMap<>(newConfig);
    }

    void revoke() {
        revoked = true;
        executor.shutdownNow();
    }

    boolean isRevoked() {
        return revoked;
    }

    private final class RegistrationImpl implements Registration {
        private final ToolProvider provider;
        private final AtomicBoolean active = new AtomicBoolean(true);

        private RegistrationImpl(ToolProvider provider) {
            this.provider = provider;
        }

        @Override
        public void close() {
            if (active.compareAndSet(true, false) && committed && onLateClose != null) {
                onLateClose.accept(provider);
            }
        }
    }

    private final class ModelRegistrationImpl implements Registration {
        private final ModelProvider provider;
        private final AtomicBoolean active = new AtomicBoolean(true);

        private ModelRegistrationImpl(ModelProvider provider) {
            this.provider = provider;
        }

        @Override
        public void close() {
            if (active.compareAndSet(true, false) && committed && onLateModelClose != null) {
                onLateModelClose.accept(provider);
            }
        }
    }

    private final class PricingRegistrationImpl implements Registration {
        private final PricingPolicy provider;
        private final AtomicBoolean active = new AtomicBoolean(true);

        private PricingRegistrationImpl(PricingPolicy provider) {
            this.provider = provider;
        }

        @Override
        public void close() {
            if (active.compareAndSet(true, false) && committed && onLatePricingClose != null) {
                onLatePricingClose.accept(provider);
            }
        }
    }

    private final class RouterRegistrationImpl implements Registration {
        private final ModelRouter router;
        private final AtomicBoolean active = new AtomicBoolean(true);

        private RouterRegistrationImpl(ModelRouter router) {
            this.router = router;
        }

        @Override
        public void close() {
            if (active.compareAndSet(true, false) && committed && onLateRouterClose != null) {
                onLateRouterClose.accept(router);
            }
        }
    }
}
