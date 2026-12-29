package com.zhiyong.HuJing.AetherEvolve.chat;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.AuthService;
import com.zhiyong.HuJing.AetherEvolve.model.ModelCatalogService;
import com.zhiyong.HuJing.AetherEvolve.model.ModelSource;

/**
 * Server-side chat history API for the single-user open-source edition. Models are called separately through
 * /api/v1/models/chat, keeping token accounting and O0 attribution on the existing path.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-29
 */
@RestController
@RequestMapping("/api/v1/chat")
public class ChatController {
    private final ChatStore store;
    private final ModelCatalogService catalog;

    public ChatController(ChatStore store, ModelCatalogService catalog) {
        this.store = store;
        this.catalog = catalog;
    }

    @GetMapping("/conversations")
    public Map<String, Object> list() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("conversations", store.list(currentUserId()));
        return result;
    }

    @PostMapping("/conversations")
    public Map<String, Object> create(@RequestBody(required = false) Map<String, Object> body) {
        Object titleValue = body == null ? null : body.get("title");
        if (titleValue != null && !(titleValue instanceof String)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_CONVERSATION_INVALID", "title必须为字符串");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("conversation", store.create(currentUserId(), (String) titleValue));
        return result;
    }

    @GetMapping("/conversations/{id}")
    public Map<String, Object> get(@PathVariable String id) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("conversation", store.get(currentUserId(), id));
        return result;
    }

    @DeleteMapping("/conversations/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        store.delete(currentUserId(), id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("deleted", id);
        return result;
    }

    @PostMapping("/conversations/{id}/turns")
    public Map<String, Object> appendTurn(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body) {
        if (body == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_TURN_INVALID", "request不能为空");
        }
        Object contentValue = body.get("content");
        if (contentValue != null && !(contentValue instanceof String)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_TURN_INVALID", "content必须为字符串");
        }
        Object modelValue = body.get("model");
        Object providerValue = body.get("providerId");
        if (!(modelValue instanceof String model) || model.isBlank()
                || !(providerValue instanceof String providerId) || providerId.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHAT_TURN_INVALID", "model与providerId不能为空");
        }
        requireSelectedModel(providerId.trim(), model.trim());
        ChatTurnResult turn = store.appendTurn(currentUserId(), id, (String) contentValue, body.get("attachments"),
                model, providerId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("userMessage", turn.userMessage());
        result.put("assistantMessage", turn.assistantMessage());
        result.put("conversation", turn.conversation());
        return result;
    }

    @PatchMapping("/conversations/{id}/messages/{messageId}")
    public Map<String, Object> updateMessage(@PathVariable String id, @PathVariable String messageId,
                                             @RequestBody(required = false) Map<String, Object> body) {
        ChatMessage message = store.updateMessage(currentUserId(), id, messageId, body);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("message", message);
        result.put("conversation", store.summary(currentUserId(), id));
        return result;
    }

    private void requireSelectedModel(String providerId, String modelId) {
        ModelSource source = catalog.findSource(providerId);
        if (source == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "MODEL_PROVIDER_NOT_FOUND", "模型源不存在: " + providerId);
        }
        if (!source.enabled()) {
            throw new ApiException(HttpStatus.CONFLICT, "MODEL_SOURCE_DISABLED", "模型源已停用: " + providerId);
        }
        boolean discovered = catalog.discoveredModels(providerId).stream().anyMatch(model -> model.id().equals(modelId));
        if (!discovered) {
            throw new ApiException(HttpStatus.NOT_FOUND, "MODEL_NOT_DISCOVERED",
                    "该模型尚未拉取到当前模型源，请先在模型页拉取并勾选: " + modelId);
        }
        if (!catalog.isModelSelected(providerId, modelId)) {
            throw new ApiException(HttpStatus.CONFLICT, "MODEL_NOT_SELECTED",
                    "模型尚未加入聊天，请先在模型页勾选: " + modelId);
        }
    }

    private static String currentUserId() {
        // Open-source edition deliberately has one user. Commercial RBAC will replace this seam with the authenticated principal.
        return AuthService.DEFAULT_USERNAME;
    }
}
