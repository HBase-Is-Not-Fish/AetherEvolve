package com.zhiyong.HuJing.AetherEvolve.pricing;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.annotation.PostConstruct;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import com.zhiyong.HuJing.AetherEvolve.ledger.TokenLedgerStore;
import tools.jackson.databind.ObjectMapper;

/**
 * Persistent built-in price table (core fallback when no plugin pricing policy is active).
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Component
public class PricingTableStore {
    private static final Logger log = LoggerFactory.getLogger(PricingTableStore.class);
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;
    private final TokenLedgerStore ledger;
    private final String configuredCurrency;
    private volatile PriceTable table;
    private volatile String loadError;

    public PricingTableStore(WorkRoot workRoot, ObjectMapper mapper, TokenLedgerStore ledger,
                             @Value("${aether.pricing.currency:USD}") String configuredCurrency) {
        this.workRoot = workRoot;
        this.mapper = mapper;
        this.ledger = ledger;
        this.configuredCurrency = configuredCurrency;
    }

    @PostConstruct
    public synchronized void init() {
        Path directory = directory();
        try {
            Files.createDirectories(directory);
            if (Files.isRegularFile(file())) {
                table = mapper.readValue(Files.readString(file(), StandardCharsets.UTF_8), PriceTable.class);
                log.info("pricing.table.loaded path={} currency={} rules={}", file(), table.currency(), table.rules().size());
            } else {
                table = defaultTable();
                persist(table);
                log.info("pricing.table.created path={} currency={} rules={}", file(), table.currency(), table.rules().size());
            }
        } catch (Exception exception) {
            loadError = exception.getClass().getSimpleName() + ": " + exception.getMessage();
            table = defaultTable();
            log.warn("pricing.table.load.failed path={} fallback=default reason={}", file(), exception.toString());
        }
    }

    public PriceTable current() {
        return table;
    }

    public String loadError() {
        return loadError;
    }

    public synchronized PriceTable update(Map<String, Object> body) {
        if (body == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PRICING_CONFIG_INVALID", "request不能为空");
        }
        PriceTable existing = table;
        String currency = existing.currency();
        if (body.containsKey("currency")) {
            Object value = body.get("currency");
            if (!(value instanceof String text) || text.isBlank()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "PRICING_CONFIG_INVALID", "currency必须是3-8位字母");
            }
            try {
                currency = new PriceTable(text, existing.rules()).currency();
            } catch (IllegalArgumentException exception) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "PRICING_CONFIG_INVALID", exception.getMessage());
            }
            if (!currency.equals(existing.currency()) && ledger.hasAny()) {
                throw new ApiException(HttpStatus.CONFLICT, "PRICING_CURRENCY_LOCKED",
                        "0.0.5 账本已有记录，本版不支持跨币种切换；请先保持原币种或使用空工作目录");
            }
        }
        List<PricingRule> rules = existing.rules();
        if (body.containsKey("rules")) {
            rules = parseRules(body.get("rules"));
        }
        PriceTable next;
        try {
            next = new PriceTable(currency, rules);
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PRICING_CONFIG_INVALID", exception.getMessage());
        }
        try {
            persist(next);
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "PRICING_CONFIG_SAVE_FAILED", exception.getMessage());
        }
        table = next;
        loadError = null;
        log.info("pricing.table.updated currency={} rules={}", next.currency(), next.rules().size());
        return next;
    }

    public Map<String, Object> tableView() {
        PriceTable current = table;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("currency", current.currency());
        List<Map<String, Object>> rules = new ArrayList<>();
        for (PricingRule rule : current.rules()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("providerId", rule.providerId());
            item.put("modelPattern", rule.modelPattern());
            item.put("promptPerMillion", rule.promptPerMillion());
            item.put("completionPerMillion", rule.completionPerMillion());
            item.put("note", rule.note());
            rules.add(item);
        }
        result.put("rules", rules);
        result.put("loadError", loadError);
        return result;
    }

    private List<PricingRule> parseRules(Object raw) {
        if (!(raw instanceof List<?> list)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PRICING_CONFIG_INVALID", "rules必须是数组");
        }
        List<PricingRule> result = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "PRICING_CONFIG_INVALID", "rules条目必须是对象");
            }
            String providerId = optionalText(map, "providerId", "*");
            String modelPattern = optionalText(map, "modelPattern", "*");
            String note = optionalText(map, "note", "");
            double prompt = requiredNumber(map, "promptPerMillion");
            double completion = requiredNumber(map, "completionPerMillion");
            try {
                result.add(new PricingRule(providerId, modelPattern, prompt, completion, note));
            } catch (IllegalArgumentException exception) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "PRICING_CONFIG_INVALID", exception.getMessage());
            }
        }
        return List.copyOf(result);
    }

    private static String optionalText(Map<?, ?> map, String key, String fallback) {
        Object value = map.get(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof String text)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PRICING_CONFIG_INVALID", key + "必须是字符串");
        }
        return text;
    }

    private static double requiredNumber(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PRICING_CONFIG_INVALID", key + "必须是非负数值");
        }
        return number.doubleValue();
    }

    private PriceTable defaultTable() {
        String currency = "USD";
        try {
            currency = new PriceTable(configuredCurrency, List.of()).currency();
        } catch (Exception exception) {
            log.warn("pricing.currency.invalid configured={} fallback=USD", configuredCurrency);
        }
        return new PriceTable(currency, List.of(new PricingRule("basalt-local", "*", 0.0, 0.0, "内置本地Basalt模型，无云端API费用")));
    }

    private void persist(PriceTable value) throws Exception {
        Files.createDirectories(directory());
        Path target = file();
        Path temp = target.resolveSibling("price-table.json.tmp-" + ProcessHandle.current().pid());
        Files.writeString(temp, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(value) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private Path directory() {
        return workRoot.path().resolve(".aether/pricing");
    }

    private Path file() {
        return directory().resolve("price-table.json");
    }
}
