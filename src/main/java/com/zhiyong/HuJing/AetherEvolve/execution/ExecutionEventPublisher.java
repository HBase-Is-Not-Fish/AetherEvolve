package com.zhiyong.HuJing.AetherEvolve.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Best-effort execution-event writer. A failure is logged and journaled; it never changes the caller's real result.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Service
public class ExecutionEventPublisher {
    private static final Logger log = LoggerFactory.getLogger(ExecutionEventPublisher.class);
    private final ExecutionEventStore store;
    private final ExecutionIngestHealthStore healthStore;

    public ExecutionEventPublisher(ExecutionEventStore store, ExecutionIngestHealthStore healthStore) {
        this.store = store;
        this.healthStore = healthStore;
    }

    public record Published(String eventId, boolean inserted, boolean duplicate, Long localSeq, boolean failed) {
    }

    public Published publish(ExecutionEventDraft draft) {
        try {
            ExecutionEventStore.AppendResult result = store.append(draft);
            return new Published(result.eventId(), result.inserted(), !result.inserted(), result.localSeq(), false);
        } catch (Exception exception) {
            healthStore.recordFailure(draft, exception);
            log.warn("execution.event.write_failed eventId={} type={} source={} reason={}",
                    draft == null ? null : draft.eventId(), draft == null ? null : draft.type(),
                    draft == null ? null : draft.source(), exception.toString());
            return new Published(draft == null ? null : draft.eventId(), false, false, null, true);
        }
    }
}
