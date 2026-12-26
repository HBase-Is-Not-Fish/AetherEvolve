package com.zhiyong.HuJing.AetherEvolve.plugin;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.CancellationToken;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public final class CancellationTokenImpl implements CancellationToken {
    private final AtomicBoolean canceled = new AtomicBoolean();
    private final List<Runnable> actions = new CopyOnWriteArrayList<>();

    @Override
    public boolean isCancellationRequested() {
        return canceled.get();
    }

    @Override
    public void onCancel(Runnable action) {
        if (action == null) {
            return;
        }
        actions.add(action);
        if (canceled.get()) {
            run(action);
        }
    }

    public boolean cancel() {
        if (canceled.compareAndSet(false, true)) {
            actions.forEach(this::run);
            return true;
        }
        return false;
    }

    private void run(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ignored) {
        }
    }
}
