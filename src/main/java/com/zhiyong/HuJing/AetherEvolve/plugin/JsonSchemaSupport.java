package com.zhiyong.HuJing.AetherEvolve.plugin;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public final class JsonSchemaSupport {
    private static final Set<String> TYPES = Set.of("object", "string", "number", "integer", "boolean", "array");
    private static final Set<String> KEYWORDS = new LinkedHashSet<>(List.of(
            "type", "properties", "required", "default", "minimum", "maximum", "enum", "items", "description", "title"));

    private JsonSchemaSupport() {
    }

    public static void validateSchema(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("schema must be an object");
        }
        for (Object key : map.keySet()) {
            if (!KEYWORDS.contains(String.valueOf(key))) {
                throw new IllegalArgumentException("unsupported schema keyword: " + key);
            }
        }
        Object typeValue = map.get("type");
        if (typeValue != null && (!(typeValue instanceof String type) || !TYPES.contains(type))) {
            throw new IllegalArgumentException("unsupported schema type: " + typeValue);
        }
        if (map.get("properties") != null) {
            if (!(map.get("properties") instanceof Map<?, ?> properties)) {
                throw new IllegalArgumentException("properties must be an object");
            }
            for (Object property : properties.values()) {
                validateSchema(property);
            }
        }
        if (map.get("required") != null) {
            if (!(map.get("required") instanceof List<?> required)) {
                throw new IllegalArgumentException("required must be an array");
            }
            for (Object name : required) {
                if (!(name instanceof String)) {
                    throw new IllegalArgumentException("required entries must be strings");
                }
            }
        }
        if (map.get("enum") != null) {
            if (!(map.get("enum") instanceof List<?> values) || values.isEmpty()) {
                throw new IllegalArgumentException("enum must be a non-empty array");
            }
        }
        if (map.get("minimum") != null && !(map.get("minimum") instanceof Number)) {
            throw new IllegalArgumentException("minimum must be a number");
        }
        if (map.get("maximum") != null && !(map.get("maximum") instanceof Number)) {
            throw new IllegalArgumentException("maximum must be a number");
        }
        if (map.get("items") != null) {
            validateSchema(map.get("items"));
        }
        if (map.get("default") != null) {
            validateValue(map, map.get("default"), "$default");
        }
    }

    public static Map<String, Object> applyDefaults(Object schemaValue, Map<String, Object> supplied) {
        if (!(schemaValue instanceof Map<?, ?> raw)) {
            throw new IllegalArgumentException("schema must be an object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> schema = (Map<String, Object>) raw;
        Map<String, Object> result = new LinkedHashMap<>();
        if (supplied != null) {
            result.putAll(supplied);
        }
        Object propertiesValue = schema.get("properties");
        if (propertiesValue instanceof Map<?, ?> properties) {
            for (Map.Entry<?, ?> entry : properties.entrySet()) {
                String name = String.valueOf(entry.getKey());
                if (!result.containsKey(name) && entry.getValue() instanceof Map<?, ?> property && property.get("default") != null) {
                    result.put(name, property.get("default"));
                }
            }
        }
        validateValue(schema, result, "$config");
        return result;
    }

    public static void validateValue(Object schemaValue, Object value, String path) {
        if (!(schemaValue instanceof Map<?, ?> schema)) {
            return;
        }
        Object enumValue = schema.get("enum");
        if (enumValue instanceof List<?> allowed && allowed.stream().noneMatch(item -> equalNumberAware(item, value))) {
            throw new IllegalArgumentException(path + " is not in enum");
        }
        Object type = schema.get("type");
        if (type == null) {
            return;
        }
        boolean valid = switch (String.valueOf(type)) {
            case "object" -> value instanceof Map<?, ?>;
            case "array" -> value instanceof List<?>;
            case "string" -> value instanceof String;
            case "boolean" -> value instanceof Boolean;
            case "integer" -> value instanceof Number number && new BigDecimal(number.toString()).stripTrailingZeros().scale() <= 0;
            case "number" -> value instanceof Number;
            default -> false;
        };
        if (!valid) {
            throw new IllegalArgumentException(path + " must be " + type);
        }
        if (value instanceof Number number) {
            BigDecimal actual = new BigDecimal(number.toString());
            if (schema.get("minimum") instanceof Number minimum && actual.compareTo(new BigDecimal(minimum.toString())) < 0) {
                throw new IllegalArgumentException(path + " is below minimum");
            }
            if (schema.get("maximum") instanceof Number maximum && actual.compareTo(new BigDecimal(maximum.toString())) > 0) {
                throw new IllegalArgumentException(path + " is above maximum");
            }
        }
        if (value instanceof Map<?, ?> object) {
            if (schema.get("required") instanceof List<?> required) {
                for (Object key : required) {
                    if (!object.containsKey(String.valueOf(key))) {
                        throw new IllegalArgumentException(path + "." + key + " is required");
                    }
                }
            }
            if (schema.get("properties") instanceof Map<?, ?> properties) {
                for (Map.Entry<?, ?> property : properties.entrySet()) {
                    String key = String.valueOf(property.getKey());
                    if (object.containsKey(key)) {
                        validateValue(property.getValue(), object.get(key), path + "." + key);
                    }
                }
            }
        }
        if (value instanceof List<?> array && schema.get("items") != null) {
            for (int index = 0; index < array.size(); index++) {
                validateValue(schema.get("items"), array.get(index), path + "[" + index + "]");
            }
        }
    }

    private static boolean equalNumberAware(Object left, Object right) {
        if (left instanceof Number a && right instanceof Number b) {
            try {
                return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0;
            } catch (NumberFormatException ignored) {
                return Objects.equals(left, right);
            }
        }
        return Objects.equals(left, right);
    }
}
