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
 * Makes tool execution idempotent per request: a tool is called at most once for a given session, requestId and
 * question, and a duplicate call (Kafka redelivery, or a client retry after an unconfirmed send) gets the recorded
 * result instead of running the tool again. This matters for tools with side effects such as {@code launchCampaign}
 * ({@code idempotentHint=false}).
 * <p>
 * The question is part of the key because the gateway and ai-service forget a requestId after an hour, while this
 * ledger keeps it for a day and the MCP server for good: a requestId reused later for another question is another
 * request, and must not be answered with the result recorded for the first one.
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

    /** Hex characters of the question fingerprint kept in the key (64 bits). */
    static final int QUESTION_HASH_LENGTH = 16;

    /**
     * {@code <sessionId>/<requestId>/<tool>/<question hash>}: one execution of a tool per request and question. The
     * hash is the start of {@link RequestKeys#fingerprint} of the query, so the key stays short (the MCP server accepts
     * up to 200 characters).
     */
    public static String idempotencyKey(ToolCallEvent call) {
        return RequestKeys.scope(call.sessionId(), call.requestId()) + "/" + call.tool() + "/"
                + RequestKeys.fingerprint(call.query()).substring(0, QUESTION_HASH_LENGTH);
    }

    private static String key(ToolCallEvent call) {
        return idempotencyKey(call);
    }
}
