package com.zhiyong.HuJing.AetherEvolve.routing;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Component;

/**
 * Deterministic complexity heuristic for the built-in default router. It is intentionally simple and
 * explainable: tool use, image input, total text length, message count and configurable complex-intent
 * keywords mark a request as complex; everything else is simple. It is not a semantic classifier.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
@Component
public class ComplexityClassifier {
    private final BuiltinRoutingConfigStore configStore;

    public ComplexityClassifier(BuiltinRoutingConfigStore configStore) {
        this.configStore = configStore;
    }

    public record Assessment(String level, String reason) {
    }

    public Assessment assess(List<Map<String, Object>> messages, boolean hasTools, int textChars, int imageCount) {
        BuiltinRoutingConfig config = configStore.current();
        int messageCount = messages == null ? 0 : messages.size();
        if (hasTools && config.complexIfTools()) {
            return new Assessment("complex", "tools present");
        }
        if (imageCount > 0 && config.complexIfImages()) {
            return new Assessment("complex", "image input present");
        }
        if (textChars > config.maxSimpleChars()) {
            return new Assessment("complex", "textChars " + textChars + " > maxSimpleChars " + config.maxSimpleChars());
        }
        if (messageCount > config.maxSimpleMessages()) {
            return new Assessment("complex", "messages " + messageCount + " > maxSimpleMessages " + config.maxSimpleMessages());
        }
        String userText = userText(messages).toLowerCase(Locale.ROOT);
        for (String keyword : config.complexKeywords()) {
            if (!keyword.isEmpty() && userText.contains(keyword.toLowerCase(Locale.ROOT))) {
                return new Assessment("complex", "keyword: " + keyword);
            }
        }
        return new Assessment("simple", "no tools/images/keywords, textChars " + textChars + " <= maxSimpleChars "
                + config.maxSimpleChars() + ", messages " + messageCount + " <= maxSimpleMessages " + config.maxSimpleMessages());
    }

    /**
     * Only user-authored text is inspected for intent keywords; assistant/tool/system text is ignored.
     */
    private static String userText(List<Map<String, Object>> messages) {
        if (messages == null) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (Map<String, Object> message : messages) {
            Object role = message.get("role");
            if (role != null && !"user".equalsIgnoreCase(String.valueOf(role))) {
                continue;
            }
            Object content = message.get("content");
            if (content instanceof String value) {
                text.append(value).append('\n');
            } else if (content instanceof List<?> parts) {
                for (Object item : parts) {
                    if (!(item instanceof Map<?, ?> part)) {
                        continue;
                    }
                    Object type = part.get("type");
                    if ("text".equalsIgnoreCase(String.valueOf(type)) && part.get("text") instanceof String value) {
                        text.append(value).append('\n');
                    }
                }
            }
        }
        return text.toString();
    }
}
