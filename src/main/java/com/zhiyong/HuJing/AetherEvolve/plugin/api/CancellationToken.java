package com.zhiyong.HuJing.AetherEvolve.plugin.api;

import java.util.concurrent.CancellationException;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public interface CancellationToken {
    boolean isCancellationRequested();

    void onCancel(Runnable action);

    default void throwIfCancelled() {
        if (isCancellationRequested()) {
            throw new CancellationException("tool call canceled");
        }
    }
}
