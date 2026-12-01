package com.beanvisionary.gateway;

import com.beanvisionary.common.RequestKeys;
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
 * Requests seen by this gateway, keyed by session and requestId ({@link RequestKeys#scope(String, String)}).
 * <p>
 * It remembers the fingerprint of each request's question, so a requestId reused in the same session for a
 * different question is rejected at the door while a retry of the same question goes through. In memory and per
 * instance; entries expire {@code app.dedup.ttl} after their last use.
 */
@Component
public class RequestTracker {

    private record Entry(String fingerprint, Instant at) {
    }

    private final Map<String, Entry> requests = new ConcurrentHashMap<>();
    private final Duration ttl;
    private final Clock clock;

    @Autowired
    public RequestTracker(@Value("${app.dedup.ttl:1h}") Duration ttl) {
        this(ttl, Clock.systemUTC());
    }

    RequestTracker(Duration ttl, Clock clock) {
        this.ttl = ttl;
        this.clock = clock;
    }

    /**
     * Binds the requestId to the question.
     *
     * @return false if the requestId is already bound to a different question in this session
     */
    public boolean claim(String sessionId, String requestId, String query) {
        String fingerprint = RequestKeys.fingerprint(query);
        Instant now = clock.instant();
        Entry entry = requests.compute(RequestKeys.scope(sessionId, requestId), (key, previous) ->
                previous == null || expired(previous, now) || previous.fingerprint().equals(fingerprint)
                        ? new Entry(fingerprint, now) : previous);
        return entry.fingerprint().equals(fingerprint);
    }

    private boolean expired(Entry entry, Instant now) {
        return entry.at().isBefore(now.minus(ttl));
    }

    @Scheduled(fixedDelayString = "${app.dedup.cleanup-interval:5m}")
    void evictExpired() {
        Instant now = clock.instant();
        requests.values().removeIf(e -> expired(e, now));
    }
}
