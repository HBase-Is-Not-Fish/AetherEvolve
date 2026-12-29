package com.zhiyong.HuJing.AetherEvolve.plugin;

import java.net.URL;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.CoreVersion;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.Registration;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.TaiyanPlugin;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ToolProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelProvider;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouter;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PricingPolicy;
import com.zhiyong.HuJing.AetherEvolve.model.ModelProviderRegistry;
import com.zhiyong.HuJing.AetherEvolve.pricing.PricingPolicyRegistry;
import com.zhiyong.HuJing.AetherEvolve.routing.ModelRouterRegistry;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@Service
public class PluginManager {
    private static final Logger log = LoggerFactory.getLogger(PluginManager.class);
    private static final long STOP_WAIT_SECONDS = 3;
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;
    private final ToolRegistry registry;
    private final ModelProviderRegistry modelRegistry;
    private final PricingPolicyRegistry pricingRegistry;
    private final ModelRouterRegistry modelRouterRegistry;
    private final ToolInvocationService invocations;
    private final Map<String, InstalledVersion> installed = new LinkedHashMap<>();
    private final Map<String, ActivePlugin> active = new ConcurrentHashMap<>();
    private final Map<String, Desired> desired = new LinkedHashMap<>();
    private final List<Map<String, Object>> tombstones = new ArrayList<>();

    public PluginManager(WorkRoot workRoot, ObjectMapper mapper, ToolRegistry registry, ModelProviderRegistry modelRegistry,
                         PricingPolicyRegistry pricingRegistry, ModelRouterRegistry modelRouterRegistry,
                         ToolInvocationService invocations) {
        this.workRoot = workRoot;
        this.mapper = mapper;
        this.registry = registry;
        this.modelRegistry = modelRegistry;
        this.pricingRegistry = pricingRegistry;
        this.modelRouterRegistry = modelRouterRegistry;
        this.invocations = invocations;
    }

    @PostConstruct
    public synchronized void initialize() {
        try {
            Files.createDirectories(pluginsRoot());
            loadState();
            rescanInternal();
            for (Map.Entry<String, Desired> item : List.copyOf(desired.entrySet())) {
                try {
                    enableInternal(item.getKey(), item.getValue().version(), item.getValue().config(), false);
                } catch (Exception exception) {
                    log.warn("plugin.restore.failed pluginId={} version={} reason={}", item.getKey(), item.getValue().version(), exception.getMessage());
                }
            }
        } catch (Exception exception) {
            log.warn("plugin.initialize.failed reason={}", exception.toString());
        }
    }

    public synchronized Map<String, Object> refresh() {
        rescanInternal();
        return describe();
    }

    public synchronized Map<String, Object> enable(String pluginId, String version, Map<String, Object> body) {
        Map<String, Object> supplied = null;
        if (body != null && body.containsKey("config")) {
            Object raw = body.get("config");
            if (!(raw instanceof Map<?, ?> map)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CONFIG", "config 必须是对象");
            }
            supplied = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                supplied.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        enableInternal(pluginId, version, supplied, true);
        return describe();
    }

    private void enableInternal(String pluginId, String version, Map<String, Object> supplied, boolean explicit) {
        if (!installed.containsKey(key(pluginId, version))) {
            rescanInternal();
        }
        InstalledVersion target = installed.get(key(pluginId, version));
        if (target == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PLUGIN_NOT_FOUND", "插件版本未发现: " + pluginId + "@" + version);
        }
        if (!target.valid || target.manifest == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PLUGIN_NOT_VALID", target.error == null ? "插件清单不合法" : target.error);
        }
        PluginManifest manifest = target.manifest;
        ActivePlugin current = active.get(pluginId);
        Map<String, Object> effective;
        try {
            Map<String, Object> base = supplied;
            if (base == null) {
                Desired previous = desired.get(pluginId);
                base = previous == null ? Map.of() : previous.config();
            }
            effective = JsonSchemaSupport.applyDefaults(manifest.configSchema(), base);
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CONFIG", exception.getMessage());
        }
        if (current != null && current.manifest.version().equals(version)) {
            if (supplied != null) {
                current.context.updateConfig(effective);
                desired.put(pluginId, new Desired(version, effective));
                try {
                    saveState();
                } catch (Exception exception) {
                    throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "PLUGIN_STATE_FAILED", exception.getMessage());
                }
                log.info("plugin.config.updated pluginId={} version={}", pluginId, version);
            }
            return;
        }
        checkDependencies(pluginId, version, manifest);
        String generation = "gen-" + UUID.randomUUID();
        PluginClassLoader loader = null;
        TaiyanPlugin instance = null;
        PluginContextImpl context = null;
        try {
            loader = new PluginClassLoader(libraryUrls(target), Thread.currentThread().getContextClassLoader());
            Class<?> mainClass = loader.loadClass(manifest.mainClass());
            if (!TaiyanPlugin.class.isAssignableFrom(mainClass)) {
                throw new IllegalArgumentException("mainClass 未实现 TaiyanPlugin");
            }
            instance = (TaiyanPlugin) mainClass.getDeclaredConstructor().newInstance();
            context = new PluginContextImpl(pluginId, version, effective);
            ClassLoader oldTccl = Thread.currentThread().getContextClassLoader();
            try {
                Thread.currentThread().setContextClassLoader(loader);
                instance.start(context);
            } finally {
                Thread.currentThread().setContextClassLoader(oldTccl);
            }
            List<ToolProvider> providers = context.activeProviders();
            List<ModelProvider> modelProviders = context.activeModelProviders();
            List<PricingPolicy> pricingPolicies = context.activePricingPolicies();
            List<ModelRouter> modelRouters = context.activeModelRouters();
            if (providers.isEmpty() && modelProviders.isEmpty() && pricingPolicies.isEmpty() && modelRouters.isEmpty()) {
                throw new IllegalArgumentException("插件未注册任何 ToolProvider、ModelProvider、PricingPolicy 或 ModelRouter");
            }
            Set<String> actualToolNames = new LinkedHashSet<>(providerNames(providers));
            Set<String> actualModelNames = new LinkedHashSet<>(modelProviderNames(modelProviders));
            Set<String> actualPricingNames = new LinkedHashSet<>(pricingPolicyNames(pricingPolicies));
            Set<String> actualRouterNames = new LinkedHashSet<>(modelRouterNames(modelRouters));
            if ((!manifest.declaredSlots().contains("ToolProvider") && !actualToolNames.isEmpty())
                    || (!manifest.declaredSlots().contains("ModelProvider") && !actualModelNames.isEmpty())
                    || (!manifest.declaredSlots().contains("PricingPolicy") && !actualPricingNames.isEmpty())
                    || (!manifest.declaredSlots().contains("ModelRouter") && !actualRouterNames.isEmpty())) {
                throw new IllegalArgumentException("manifest slots 与已注册扩展槽不一致");
            }
            if ((manifest.declaredSlots().contains("ToolProvider") && actualToolNames.isEmpty())
                    || (manifest.declaredSlots().contains("ModelProvider") && actualModelNames.isEmpty())
                    || (manifest.declaredSlots().contains("PricingPolicy") && actualPricingNames.isEmpty())
                    || (manifest.declaredSlots().contains("ModelRouter") && actualRouterNames.isEmpty())) {
                throw new IllegalArgumentException("manifest slots 声明的扩展槽未注册任何实现");
            }
            if (manifest.declaredToolKeys() != null && !actualToolNames.equals(manifest.declaredToolKeys())) {
                throw new IllegalArgumentException("manifest slots.keys 与实际注册工具不一致");
            }
            if (manifest.declaredModelKeys() != null && !actualModelNames.equals(manifest.declaredModelKeys())) {
                throw new IllegalArgumentException("manifest slots.keys 与实际注册模型提供方不一致");
            }
            if (manifest.declaredPricingKeys() != null && !actualPricingNames.equals(manifest.declaredPricingKeys())) {
                throw new IllegalArgumentException("manifest slots.keys 与实际注册计价策略不一致");
            }
            if (manifest.declaredRouterKeys() != null && !actualRouterNames.equals(manifest.declaredRouterKeys())) {
                throw new IllegalArgumentException("manifest slots.keys 与实际注册路由策略不一致");
            }
            registry.activateGeneration(pluginId, version, generation, providers);
            modelRegistry.activateGeneration(pluginId, generation, modelProviders);
            pricingRegistry.activateGeneration(pluginId, version, generation, pricingPolicies);
            modelRouterRegistry.activateGeneration(pluginId, version, generation, modelRouters);
            ActivePlugin newActive = new ActivePlugin(manifest, instance, context, loader, generation);
            context.commit(provider -> registry.removeProvider(pluginId, provider),
                    provider -> modelRegistry.removeProvider(pluginId, provider),
                    provider -> pricingRegistry.removeProvider(pluginId, provider),
                    provider -> modelRouterRegistry.removeProvider(pluginId, provider));
            active.put(pluginId, newActive);
            desired.put(pluginId, new Desired(version, effective));
            target.state = "active";
            target.error = null;
            target.tools = providerNames(providers);
            target.models = modelProviderNames(modelProviders);
            target.pricingPolicies = pricingPolicyNames(pricingPolicies);
            target.routers = modelRouterNames(modelRouters);
            for (InstalledVersion entry : installed.values()) {
                if (entry.id.equals(pluginId) && !entry.version.equals(version) && !"invalid".equals(entry.state)) {
                    entry.state = "validated";
                }
            }
            saveState();
            if (current != null) {
                detach(current);
            }
            String tccl = "plugin.enabled";
            log.info("{} pluginId={} version={} generation={} tools={} models={} pricingPolicies={} routers={}",
                    tccl, pluginId, version, generation, target.tools, target.models, target.pricingPolicies, target.routers);
        } catch (Exception exception) {
            if (context != null) {
                context.revoke();
            }
            if (instance != null) {
                stopBestEffort(instance, loader, pluginId + "@" + version + "-failed-start");
            }
            if (loader != null) {
                try {
                    loader.close();
                } catch (Exception ignored) {
                }
            }
            registry.removeOwner(pluginId);
            modelRegistry.removeOwner(pluginId);
            pricingRegistry.removeOwner(pluginId);
            modelRouterRegistry.removeOwner(pluginId);
            if (current != null) {
                restoreActiveRegistry(current);
                target.state = "failed";
                target.tools = List.of();
                target.models = List.of();
                target.pricingPolicies = List.of();
                target.routers = List.of();
                target.error = exception.getMessage();
                active.put(pluginId, current);
            } else {
                target.state = "failed";
                target.tools = List.of();
                target.models = List.of();
                target.pricingPolicies = List.of();
                target.routers = List.of();
                target.error = exception.getMessage();
            }
            log.warn("plugin.enable.failed pluginId={} version={} reason={}", pluginId, version, exception.toString());
            if (exception instanceof ApiException api) {
                throw api;
            }
            throw new ApiException(HttpStatus.BAD_REQUEST, "PLUGIN_START_FAILED", exception.getClass().getSimpleName() + ": " + exception.getMessage());
        }
    }

    public synchronized Map<String, Object> disable(String pluginId) {
        ActivePlugin current = active.get(pluginId);
        if (current != null) {
            detach(current);
        }
        desired.remove(pluginId);
        InstalledVersion entry = current == null ? null : installed.get(key(pluginId, current.manifest.version()));
        if (entry != null) {
            entry.state = "disabled";
        }
        saveStateQuietly();
        return describe();
    }

    public synchronized Map<String, Object> uninstall(String pluginId, String version) {
        InstalledVersion target = installed.get(key(pluginId, version));
        if (target == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PLUGIN_NOT_FOUND", "插件版本未发现");
        }
        ActivePlugin current = active.get(pluginId);
        if (current != null && current.manifest.version().equals(version)) {
            detach(current);
            desired.remove(pluginId);
        }
        Path versionDir = target.path.toAbsolutePath().normalize();
        Path root = pluginsRoot().toAbsolutePath().normalize();
        if (!versionDir.startsWith(root) || versionDir.equals(root)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PATH", "插件路径越界");
        }
        try {
            if (Files.exists(versionDir)) {
                try (Stream<Path> stream = Files.walk(versionDir)) {
                    for (Path path : stream.sorted((a, b) -> b.compareTo(a)).toList()) {
                        Files.deleteIfExists(path);
                    }
                }
            }
            Path parent = versionDir.getParent();
            if (parent != null && Files.isDirectory(parent)) {
                try (Stream<Path> list = Files.list(parent)) {
                    if (list.findAny().isEmpty()) {
                        Files.deleteIfExists(parent);
                    }
                }
            }
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "PLUGIN_UNINSTALL_FAILED", exception.getMessage());
        }
        installed.remove(key(pluginId, version));
        Map<String, Object> tombstone = new LinkedHashMap<>();
        tombstone.put("pluginId", pluginId);
        tombstone.put("version", version);
        tombstone.put("uninstalledAt", Instant.now().toString());
        tombstones.add(tombstone);
        saveStateQuietly();
        log.info("plugin.uninstalled pluginId={} version={}", pluginId, version);
        return describe();
    }

    private void detach(ActivePlugin old) {
        old.context.revoke();
        boolean wasCurrent = active.remove(old.manifest.id(), old);
        if (wasCurrent) {
            registry.removeOwner(old.manifest.id());
            modelRegistry.removeOwner(old.manifest.id());
            pricingRegistry.removeOwner(old.manifest.id());
            modelRouterRegistry.removeOwner(old.manifest.id());
        }
        invocations.cancelGeneration(old.manifest.id(), old.generation);
        stopBestEffort(old.instance, old.loader, old.manifest.id() + "@" + old.manifest.version());
        try {
            old.loader.close();
        } catch (Exception ignored) {
        }
        log.info("plugin.unloaded pluginId={} version={} generation={}", old.manifest.id(), old.manifest.version(), old.generation);
    }

    private void stopBestEffort(TaiyanPlugin instance, ClassLoader loader, String label) {
        ExecutorService stopper = Executors.newVirtualThreadPerTaskExecutor();
        ClassLoader old = Thread.currentThread().getContextClassLoader();
        try {
            Future<?> future = stopper.submit(() -> {
                Thread.currentThread().setContextClassLoader(loader);
                try {
                    instance.stop();
                } catch (Exception exception) {
                    log.warn("plugin.stop.failed plugin={} reason={}", label, exception.toString());
                }
            });
            try {
                future.get(STOP_WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (TimeoutException exception) {
                future.cancel(true);
                log.warn("plugin.stop.timeout plugin={} waitSeconds={}", label, STOP_WAIT_SECONDS);
            } catch (Exception exception) {
                log.warn("plugin.stop.failed plugin={} reason={}", label, exception.toString());
            }
        } finally {
            stopper.shutdownNow();
            Thread.currentThread().setContextClassLoader(old);
        }
    }

    private void restoreActiveRegistry(ActivePlugin current) {
        try {
            registry.activateGeneration(current.manifest.id(), current.manifest.version(), current.generation, current.context.activeProviders());
            modelRegistry.activateGeneration(current.manifest.id(), current.generation, current.context.activeModelProviders());
            pricingRegistry.activateGeneration(current.manifest.id(), current.manifest.version(), current.generation,
                    current.context.activePricingPolicies());
            modelRouterRegistry.activateGeneration(current.manifest.id(), current.manifest.version(), current.generation,
                    current.context.activeModelRouters());
        } catch (Exception exception) {
            log.warn("plugin.old_registry_restore.failed pluginId={} reason={}", current.manifest.id(), exception.getMessage());
        }
    }

    private void checkDependencies(String pluginId, String version, PluginManifest manifest) {
        Map<String, List<String>> graph = new LinkedHashMap<>();
        for (InstalledVersion entry : installed.values()) {
            if (entry.valid && entry.manifest != null) {
                graph.putIfAbsent(entry.manifest.id(), entry.manifest.requiredDependencies());
            }
        }
        graph.put(pluginId, manifest.requiredDependencies());
        if (hasCycle(pluginId, graph, new HashSet<>(), new HashSet<>())) {
            throw new ApiException(HttpStatus.CONFLICT, "PLUGIN_DEPENDENCY_CYCLE", "插件依赖形成环");
        }
        for (String dependency : manifest.requiredDependencies()) {
            if (dependency.equals(pluginId) || !active.containsKey(dependency)) {
                throw new ApiException(HttpStatus.CONFLICT, "PLUGIN_DEPENDENCY_MISSING", "缺少必需依赖: " + dependency);
            }
        }
    }

    private boolean hasCycle(String node, Map<String, List<String>> graph, Set<String> visiting, Set<String> visited) {
        if (visiting.contains(node)) {
            return true;
        }
        if (!visited.add(node)) {
            return false;
        }
        visiting.add(node);
        for (String next : graph.getOrDefault(node, List.of())) {
            if (graph.containsKey(next) && hasCycle(next, graph, visiting, visited)) {
                return true;
            }
        }
        visiting.remove(node);
        return false;
    }

    private URL[] libraryUrls(InstalledVersion entry) throws Exception {
        Path lib = entry.path.resolve("lib");
        if (!Files.isDirectory(lib)) {
            throw new IllegalArgumentException("插件缺少 lib/ 目录");
        }
        try (Stream<Path> paths = Files.list(lib)) {
            List<URL> urls = paths.filter(path -> path.getFileName().toString().endsWith(".jar")).sorted().map(path -> {
                try {
                    return path.toUri().toURL();
                } catch (Exception exception) {
                    throw new IllegalStateException(exception);
                }
            }).toList();
            if (urls.isEmpty()) {
                throw new IllegalArgumentException("插件 lib/ 下没有 jar");
            }
            return urls.toArray(URL[]::new);
        }
    }

    private void rescanInternal() {
        Map<String, InstalledVersion> next = scan();
        for (String id : List.copyOf(active.keySet())) {
            ActivePlugin running = active.get(id);
            InstalledVersion match = next.get(key(id, running.manifest.version()));
            if (match == null || !match.valid) {
                detach(running);
                desired.remove(id);
            }
        }
        installed.clear();
        installed.putAll(next);
        for (ActivePlugin running : active.values()) {
            InstalledVersion entry = installed.get(key(running.manifest.id(), running.manifest.version()));
            if (entry != null) {
                entry.state = "active";
                entry.error = null;
                entry.tools = running.tools();
                entry.routers = running.routers();
            }
        }
        saveStateQuietly();
    }

    private Map<String, InstalledVersion> scan() {
        Map<String, InstalledVersion> result = new LinkedHashMap<>();
        Path root = pluginsRoot();
        try {
            Files.createDirectories(root);
            try (Stream<Path> ids = Files.list(root)) {
                for (Path idDir : ids.filter(Files::isDirectory).sorted().toList()) {
                    String folderId = idDir.getFileName().toString();
                    try (Stream<Path> versions = Files.list(idDir)) {
                        for (Path versionDir : versions.filter(Files::isDirectory).sorted().toList()) {
                            String folderVersion = versionDir.getFileName().toString();
                            InstalledVersion entry = new InstalledVersion(folderId, folderVersion, versionDir);
                            result.put(key(folderId, folderVersion), entry);
                            try {
                                Path manifestFile = versionDir.resolve("taiyan-plugin.json");
                                if (!Files.isRegularFile(manifestFile)) {
                                    throw new IllegalArgumentException("缺少 taiyan-plugin.json");
                                }
                                JsonNode rootNode;
                                try {
                                    rootNode = mapper.readTree(manifestFile.toFile());
                                } catch (Exception exception) {
                                    throw new IllegalArgumentException("清单 JSON 不合法");
                                }
                                PluginManifest manifest = PluginManifest.parse(rootNode, mapper);
                                if (!manifest.id().equals(folderId) || !manifest.version().equals(folderVersion)) {
                                    throw new IllegalArgumentException("目录名必须与 manifest id/version 一致");
                                }
                                if (!manifest.supportsCore(CoreVersion.VERSION)) {
                                    throw new IllegalArgumentException("coreRange 不兼容当前核心 " + CoreVersion.VERSION);
                                }
                                entry.manifest = manifest;
                                entry.valid = true;
                                entry.state = "validated";
                            } catch (Exception exception) {
                                entry.valid = false;
                                entry.state = "invalid";
                                entry.error = exception.getMessage();
                            }
                        }
                    }
                }
            }
        } catch (Exception exception) {
            log.warn("plugin.scan.failed reason={}", exception.toString());
        }
        return result;
    }

    public synchronized Map<String, Object> describe() {
        Map<String, Map<String, Object>> groups = new LinkedHashMap<>();
        for (InstalledVersion entry : installed.values()) {
            Map<String, Object> group = groups.computeIfAbsent(entry.id, id -> {
                Map<String, Object> value = new LinkedHashMap<>();
                value.put("id", id);
                value.put("name", id);
                value.put("activeVersion", null);
                value.put("versions", new ArrayList<Map<String, Object>>());
                return value;
            });
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("version", entry.version);
            item.put("valid", entry.valid);
            item.put("state", entry.state);
            item.put("error", entry.error);
            item.put("tools", entry.tools);
            item.put("models", entry.models);
            item.put("pricingPolicies", entry.pricingPolicies);
            item.put("routers", entry.routers);
            item.put("requiredDependencies", entry.manifest == null ? List.of() : entry.manifest.requiredDependencies());
            item.put("optionalDependencies", entry.manifest == null ? List.of() : entry.manifest.optionalDependencies());
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> versions = (List<Map<String, Object>>) group.get("versions");
            versions.add(item);
            if (entry.manifest != null) {
                group.put("name", entry.manifest.name());
            }
            if ("active".equals(entry.state)) {
                group.put("activeVersion", entry.version);
            }
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("plugins", new ArrayList<>(groups.values()));
        response.put("tombstones", List.copyOf(tombstones));
        return response;
    }

    private List<String> providerNames(List<ToolProvider> providers) {
        List<String> names = new ArrayList<>();
        for (ToolProvider provider : providers) {
            if (provider.descriptor() != null) {
                names.add(provider.descriptor().name());
            }
        }
        return names;
    }

    private List<String> modelProviderNames(List<ModelProvider> providers) {
        List<String> names = new ArrayList<>();
        for (ModelProvider provider : providers) {
            if (provider.descriptor() != null) {
                names.add(provider.descriptor().name());
            }
        }
        return names;
    }

    private List<String> pricingPolicyNames(List<PricingPolicy> providers) {
        List<String> names = new ArrayList<>();
        for (PricingPolicy provider : providers) {
            if (provider.descriptor() != null) {
                names.add(provider.descriptor().name());
            }
        }
        return names;
    }

    private List<String> modelRouterNames(List<ModelRouter> routers) {
        List<String> names = new ArrayList<>();
        for (ModelRouter router : routers) {
            if (router.descriptor() != null) {
                names.add(router.descriptor().name());
            }
        }
        return names;
    }

    private Path pluginsRoot() {
        return workRoot.path().resolve("plugins");
    }

    private Path stateFile() {
        return workRoot.path().resolve(".aether/plugins/state.json");
    }

    private void loadState() throws Exception {
        Path file = stateFile();
        if (!Files.isRegularFile(file)) {
            return;
        }
        JsonNode root;
        try {
            root = mapper.readTree(file.toFile());
        } catch (Exception exception) {
            log.warn("plugin.state.unreadable reason={}", exception.getMessage());
            return;
        }
        JsonNode enabled = root.path("enabled");
        if (enabled.isObject()) {
            for (var field : enabled.properties()) {
                JsonNode item = field.getValue();
                String version = item.path("version").asString();
                JsonNode configNode = item.path("config");
                Map<String, Object> config = new LinkedHashMap<>();
                if (configNode.isObject()) {
                    for (var value : configNode.properties()) {
                        config.put(value.getKey(), mapper.convertValue(value.getValue(), Object.class));
                    }
                }
                if (!version.isBlank() && !configNode.isMissingNode()) {
                    desired.put(field.getKey(), new Desired(version, config));
                }
            }
        }
        JsonNode savedTombstones = root.path("tombstones");
        if (savedTombstones.isArray()) {
            for (JsonNode node : savedTombstones) {
                @SuppressWarnings("unchecked")
                Map<String, Object> tombstone = mapper.convertValue(node, LinkedHashMap.class);
                tombstones.add(tombstone);
            }
        }
    }

    private void saveStateQuietly() {
        try {
            saveState();
        } catch (Exception exception) {
            log.warn("plugin.state.save.failed reason={}", exception.toString());
        }
    }

    private void saveState() throws Exception {
        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> enabled = new LinkedHashMap<>();
        for (Map.Entry<String, Desired> item : desired.entrySet()) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("version", item.getValue().version());
            value.put("config", item.getValue().config());
            enabled.put(item.getKey(), value);
        }
        root.put("enabled", enabled);
        root.put("tombstones", tombstones);
        Path file = stateFile();
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), ".plugin-state-", ".tmp");
        try {
            mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), root);
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String key(String id, String version) {
        return id + "@" + version;
    }

    @PreDestroy
    public synchronized void shutdown() {
        for (ActivePlugin plugin : List.copyOf(active.values())) {
            detach(plugin);
        }
    }

    private record Desired(String version, Map<String, Object> config) {
    }

    private static final class InstalledVersion {
        private final String id;
        private final String version;
        private final Path path;
        private PluginManifest manifest;
        private boolean valid;
        private String state = "discovered";
        private String error;
        private List<String> tools = new ArrayList<>();
        private List<String> models = new ArrayList<>();
        private List<String> pricingPolicies = new ArrayList<>();
        private List<String> routers = new ArrayList<>();

        private InstalledVersion(String id, String version, Path path) {
            this.id = id;
            this.version = version;
            this.path = path;
        }
    }

    private static final class ActivePlugin {
        private final PluginManifest manifest;
        private final TaiyanPlugin instance;
        private final PluginContextImpl context;
        private final PluginClassLoader loader;
        private final String generation;

        private ActivePlugin(PluginManifest manifest, TaiyanPlugin instance, PluginContextImpl context, PluginClassLoader loader, String generation) {
            this.manifest = manifest;
            this.instance = instance;
            this.context = context;
            this.loader = loader;
            this.generation = generation;
        }

        private List<String> tools() {
            List<String> result = new ArrayList<>();
            for (ToolProvider provider : context.activeProviders()) {
                result.add(provider.descriptor().name());
            }
            return result;
        }

        private List<String> routers() {
            List<String> result = new ArrayList<>();
            for (ModelRouter router : context.activeModelRouters()) {
                result.add(router.descriptor().name());
            }
            return result;
        }
    }
}
