package com.beanvisionary.ai.chat;

import org.springframework.beans.factory.annotation.Autowired;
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
 * Remembers which chat requests and tool results already produced a confirmed output, so a redelivered or retried
 * record (same session and requestId) is not processed twice.
 * <p>
 * A key is marked only after Kafka acknowledged the output: a failed attempt stays eligible for retry. Each key keeps
 * the fingerprint of the payload it was processed with, so a requestId reused for a different question can be told
 * apart from a retry. The registry is in memory (one instance, lost on restart); a horizontally scaled deployment
 * would need a shared store.
 */
@Component
public class ProcessedRequests {

    private record Entry(String fingerprint, Instant at) {
    }

    private final Map<String, Entry> done = new ConcurrentHashMap<>();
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
        return fingerprint(key).isPresent();
    }

    /** Fingerprint recorded for a processed key, or empty if the key was not processed within the TTL. */
    public Optional<String> fingerprint(String key) {
        Entry entry = done.get(key);
        return entry != null && entry.at().isAfter(clock.instant().minus(ttl))
                ? Optional.of(entry.fingerprint()) : Optional.empty();
    }

    public void markDone(String key) {
        markDone(key, "");
    }

    public void markDone(String key, String fingerprint) {
        done.put(key, new Entry(fingerprint, clock.instant()));
    }

    @Scheduled(fixedDelayString = "${app.dedup.cleanup-interval:5m}")
    void evictExpired() {
        Instant threshold = clock.instant().minus(ttl);
        done.values().removeIf(e -> e.at().isBefore(threshold));
    }
}
