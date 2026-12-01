package com.beanvisionary.tool;

import com.beanvisionary.common.RequestKeys;
import com.beanvisionary.common.ToolCallEvent;
import com.beanvisionary.common.ToolResultEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Makes tool execution idempotent per request: a tool is called at most once for a given session and requestId, and
 * a duplicate call (Kafka redelivery, or a client retry after an unconfirmed send) gets the recorded result instead of
 * running the tool again. This matters for tools with side effects such as {@code launchCampaign}
 * ({@code idempotentHint=false}).
 * <p>
 * Every call that reached the MCP server is recorded, including failures, because a timed-out call may still have
 * run. The ledger is in memory (one instance, lost on restart). Its key is also sent to the MCP server as an
 * idempotency key ({@link #idempotencyKey}), so a side-effecting tool that honours it ({@code launchCampaign}) still
 * runs once when a call is redelivered after a restart.
 */
@Component
public class ExecutionLedger {

    private record Entry(ToolResultEvent result, Instant at) {
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final Duration ttl;
    private final Clock clock;

    public ExecutionLedger(@Value("${app.tools.idempotency-ttl:24h}") Duration ttl, Clock clock) {
        this.ttl = ttl;
        this.clock = clock;
    }

    public Optional<ToolResultEvent> find(ToolCallEvent call) {
        Entry entry = entries.get(key(call));
        return entry == null || entry.at().isBefore(clock.instant().minus(ttl))
                ? Optional.empty() : Optional.of(entry.result());
    }

    public void record(ToolCallEvent call, ToolResultEvent result) {
        entries.put(key(call), new Entry(result, clock.instant()));
    }

    @Scheduled(fixedDelayString = "${app.tools.idempotency-cleanup-interval:10m}")
    void evictExpired() {
        Instant threshold = clock.instant().minus(ttl);
        entries.values().removeIf(e -> e.at().isBefore(threshold));
    }

    /** {@code <sessionId>/<requestId>/<tool>}: one execution of a tool per request. */
    public static String idempotencyKey(ToolCallEvent call) {
        return RequestKeys.scope(call.sessionId(), call.requestId()) + "/" + call.tool();
    }

    private static String key(ToolCallEvent call) {
        return idempotencyKey(call);
    }
}
