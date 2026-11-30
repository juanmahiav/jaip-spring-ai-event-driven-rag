package com.beanvisionary.ai.chat;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Remembers which chat requests and tool results already produced a confirmed output, so a redelivered or retried
 * record (same requestId) is not processed twice.
 * <p>
 * A key is marked only after Kafka acknowledged the output: a failed attempt stays eligible for retry. The registry
 * is in memory (one instance, lost on restart); a horizontally scaled deployment would need a shared store.
 */
@Component
public class ProcessedRequests {

    private final Map<String, Instant> done = new ConcurrentHashMap<>();
    private final Duration ttl;
    private final Clock clock;

    @Autowired
    public ProcessedRequests(@Value("${app.dedup.ttl:1h}") Duration ttl) {
        this(ttl, Clock.systemUTC());
    }

    ProcessedRequests(Duration ttl, Clock clock) {
        this.ttl = ttl;
        this.clock = clock;
    }

    public boolean isDone(String key) {
        Instant at = done.get(key);
        return at != null && at.isAfter(clock.instant().minus(ttl));
    }

    public void markDone(String key) {
        done.put(key, clock.instant());
    }

    @Scheduled(fixedDelayString = "${app.dedup.cleanup-interval:5m}")
    void evictExpired() {
        Instant threshold = clock.instant().minus(ttl);
        done.values().removeIf(t -> t.isBefore(threshold));
    }
}
