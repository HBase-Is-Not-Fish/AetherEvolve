package com.zhiyong.HuJing.AetherEvolve.pricing;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record PriceTable(String currency, List<PricingRule> rules) {
    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3,8}$");

    public PriceTable {
        currency = currency == null ? "" : currency.trim().toUpperCase(Locale.ROOT);
        if (!CURRENCY.matcher(currency).matches()) {
            throw new IllegalArgumentException("currency must be 3-8 ASCII letters");
        }
        rules = rules == null ? List.of() : List.copyOf(rules);
    }
}
