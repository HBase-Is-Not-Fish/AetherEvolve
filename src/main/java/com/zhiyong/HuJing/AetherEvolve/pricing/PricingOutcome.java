package com.zhiyong.HuJing.AetherEvolve.pricing;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Price snapshot persisted with one token-ledger row. Missing values are null, never a fake zero.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
public record PricingOutcome(
        String status,
        String policy,
        String currency,
        Double promptCost,
        Double completionCost,
        Double totalCost,
        boolean fallback,
        String note) {
    public static final String PRICED = "priced";
    public static final String UNPRICED = "unpriced";
    public static final String USAGE_MISSING = "usage_missing";

    public PricingOutcome {
        status = status == null ? USAGE_MISSING : status;
        policy = policy == null ? "" : policy;
        currency = currency == null ? "" : currency;
        note = note == null ? "" : note;
    }

    public boolean isPriced() {
        return PRICED.equals(status) && totalCost != null;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("status", status);
        map.put("policy", policy);
        map.put("currency", currency);
        map.put("promptCost", promptCost);
        map.put("completionCost", completionCost);
        map.put("totalCost", totalCost);
        map.put("fallback", fallback);
        map.put("note", note);
        return map;
    }
}
