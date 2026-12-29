package com.zhiyong.HuJing.AetherEvolve.plugin;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
record PluginManifest(
        int manifestVersion,
        String id,
        String name,
        String version,
        String apiVersion,
        String coreRange,
        String mainClass,
        String license,
        List<String> requiredDependencies,
        List<String> optionalDependencies,
        Map<String, Object> configSchema,
        Set<String> declaredSlots,
        Set<String> declaredToolKeys,
        Set<String> declaredModelKeys,
        Set<String> declaredPricingKeys,
        Set<String> declaredRouterKeys) {
    private static final Pattern ID = Pattern.compile("^[a-z][a-z0-9]*(?:[.-][a-z0-9]+)+$");
    private static final Pattern SEMVER = Pattern.compile("^\\d+\\.\\d+\\.\\d+(?:[-+][0-9A-Za-z.-]+)?$");
    private static final Pattern BOUND = Pattern.compile("(>=|<=|>|<)\\s*(\\d+(?:\\.\\d+){1,3})");

    static PluginManifest parse(JsonNode root, ObjectMapper mapper) {
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("manifest must be a JSON object");
        }
        int manifestVersion = root.path("manifestVersion").asInt(-1);
        if (manifestVersion != 1) {
            throw new IllegalArgumentException("manifestVersion must be 1");
        }
        String id = requiredText(root, "id");
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid plugin id");
        }
        String name = requiredText(root, "name");
        String version = requiredText(root, "version");
        if (!SEMVER.matcher(version).matches()) {
            throw new IllegalArgumentException("invalid plugin version");
        }
        String apiVersion = requiredText(root, "apiVersion");
        if (!"0.1".equals(apiVersion)) {
            throw new IllegalArgumentException("unsupported apiVersion: " + apiVersion);
        }
        String coreRange = requiredText(root, "coreRange");
        String license = requiredText(root, "license");
        JsonNode entrypoints = root.get("entrypoints");
        JsonNode javaEntry = entrypoints == null || !entrypoints.isObject() ? null : entrypoints.get("java");
        if (javaEntry == null || !javaEntry.isObject() || !"in-process".equals(javaEntry.path("kind").asString())) {
            throw new IllegalArgumentException("entrypoints.java.kind must be in-process");
        }
        String mainClass = javaEntry.path("mainClass").asString();
        if (mainClass.isBlank()) {
            throw new IllegalArgumentException("entrypoints.java.mainClass is required");
        }
        JsonNode configNode = root.get("configSchema");
        if (configNode == null || !configNode.isObject()) {
            throw new IllegalArgumentException("configSchema must be an object");
        }
        Object rawSchema = mapper.convertValue(configNode, Object.class);
        if (!(rawSchema instanceof Map<?, ?> rawMap) || !"object".equals(rawMap.get("type"))) {
            throw new IllegalArgumentException("configSchema.type must be object");
        }
        JsonSchemaSupport.validateSchema(rawSchema);
        @SuppressWarnings("unchecked")
        Map<String, Object> configSchema = (Map<String, Object>) rawSchema;

        JsonNode slots = root.get("slots");
        if (slots == null || !slots.isArray() || slots.isEmpty()) {
            throw new IllegalArgumentException("slots must be a non-empty array");
        }
        Set<String> declaredSlots = new LinkedHashSet<>();
        Set<String> declaredToolKeys = new LinkedHashSet<>();
        Set<String> declaredModelKeys = new LinkedHashSet<>();
        Set<String> declaredPricingKeys = new LinkedHashSet<>();
        Set<String> declaredRouterKeys = new LinkedHashSet<>();
        boolean sawKeys = false;
        for (JsonNode slotNode : slots) {
            String slot;
            if (slotNode.isString()) {
                slot = slotNode.asString();
            } else if (slotNode.isObject()) {
                for (String field : slotNode.propertyNames()) {
                    if (!"slot".equals(field) && !"keys".equals(field)) {
                        throw new IllegalArgumentException("unsupported slot declaration field: " + field);
                    }
                }
                slot = slotNode.path("slot").asString();
                if (slotNode.has("keys")) {
                    JsonNode keys = slotNode.get("keys");
                    if (!keys.isArray()) {
                        throw new IllegalArgumentException("slot keys must be an array");
                    }
                    sawKeys = true;
                    for (JsonNode key : keys) {
                        if (!key.isString() || key.asString().isBlank()) {
                            throw new IllegalArgumentException("slot keys must be non-empty strings");
                        }
                    }
                }
            } else {
                throw new IllegalArgumentException("slot declaration must be string or object");
            }
            if (!"ToolProvider".equals(slot) && !"ModelProvider".equals(slot) && !"PricingPolicy".equals(slot)
                    && !"ModelRouter".equals(slot)) {
                throw new IllegalArgumentException("unsupported slot: " + slot);
            }
            declaredSlots.add(slot);
            if (slotNode.isObject() && slotNode.has("keys")) {
                JsonNode keys = slotNode.get("keys");
                for (JsonNode key : keys) {
                    if ("ToolProvider".equals(slot)) {
                        declaredToolKeys.add(key.asString());
                    } else if ("ModelProvider".equals(slot)) {
                        declaredModelKeys.add(key.asString());
                    } else if ("PricingPolicy".equals(slot)) {
                        declaredPricingKeys.add(key.asString());
                    } else {
                        declaredRouterKeys.add(key.asString());
                    }
                }
            }
        }
        if (sawKeys && declaredToolKeys.isEmpty() && declaredModelKeys.isEmpty() && declaredPricingKeys.isEmpty()
                && declaredRouterKeys.isEmpty()) {
            throw new IllegalArgumentException("slot keys cannot be empty when declared");
        }
        List<String> required = dependencies(root, "required", mapper);
        List<String> optional = dependencies(root, "optional", mapper);
        for (String dependency : required) {
            if (optional.contains(dependency)) {
                throw new IllegalArgumentException("dependency cannot be both required and optional: " + dependency);
            }
        }
        return new PluginManifest(1, id, name, version, apiVersion, coreRange, mainClass, license,
                required, optional, configSchema, Set.copyOf(declaredSlots),
                sawKeys && !declaredToolKeys.isEmpty() ? Set.copyOf(declaredToolKeys) : null,
                sawKeys && !declaredModelKeys.isEmpty() ? Set.copyOf(declaredModelKeys) : null,
                sawKeys && !declaredPricingKeys.isEmpty() ? Set.copyOf(declaredPricingKeys) : null,
                sawKeys && !declaredRouterKeys.isEmpty() ? Set.copyOf(declaredRouterKeys) : null);
    }

    private static String requiredText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || !node.isString() || node.asString().isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return node.asString();
    }

    private static List<String> dependencies(JsonNode root, String field, ObjectMapper mapper) {
        JsonNode dependencies = root.get("dependencies");
        if (dependencies == null || dependencies.isNull()) {
            return List.of();
        }
        if (!dependencies.isObject()) {
            throw new IllegalArgumentException("dependencies must be an object");
        }
        for (String name : dependencies.propertyNames()) {
            if (!"required".equals(name) && !"optional".equals(name)) {
                throw new IllegalArgumentException("unsupported dependencies field: " + name);
            }
        }
        JsonNode node = dependencies.get(field);
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException("dependencies." + field + " must be an array");
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isString() || !ID.matcher(item.asString()).matches()) {
                throw new IllegalArgumentException("invalid dependency plugin id");
            }
            if (!values.contains(item.asString())) {
                values.add(item.asString());
            }
        }
        return List.copyOf(values);
    }

    boolean supportsCore(String coreVersion) {
        int[] current = parts(coreVersion);
        Matcher matcher = BOUND.matcher(coreRange);
        int cursor = 0;
        int found = 0;
        while (matcher.find()) {
            if (!coreRange.substring(cursor, matcher.start()).isBlank()) {
                throw new IllegalArgumentException("invalid coreRange");
            }
            int[] bound = parts(matcher.group(2));
            int compare = compare(current, bound);
            String operator = matcher.group(1);
            boolean pass = switch (operator) {
                case ">=" -> compare >= 0;
                case "<=" -> compare <= 0;
                case ">" -> compare > 0;
                case "<" -> compare < 0;
                default -> false;
            };
            if (!pass) {
                return false;
            }
            cursor = matcher.end();
            found++;
        }
        if (found == 0 || !coreRange.substring(cursor).isBlank()) {
            throw new IllegalArgumentException("invalid coreRange");
        }
        return true;
    }

    private static int[] parts(String version) {
        if (version == null) {
            throw new IllegalArgumentException("version is null");
        }
        String[] split = version.split("-")[0].split("\\.");
        if (split.length < 2 || split.length > 4) {
            throw new IllegalArgumentException("version must have 2-4 numeric parts");
        }
        int[] result = new int[4];
        for (int i = 0; i < split.length; i++) {
            if (!split[i].matches("\\d+")) {
                throw new IllegalArgumentException("invalid version: " + version);
            }
            result[i] = Integer.parseInt(split[i]);
        }
        return result;
    }

    private static int compare(int[] left, int[] right) {
        for (int i = 0; i < 4; i++) {
            int comparison = Integer.compare(left[i], right[i]);
            if (comparison != 0) {
                return comparison;
            }
        }
        return 0;
    }
}
