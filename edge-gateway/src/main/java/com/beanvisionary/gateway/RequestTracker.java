package com.beanvisionary.gateway;

import com.beanvisionary.common.ChatResponse;
import com.beanvisionary.common.RequestKeys;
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
 * Requests seen by this gateway, keyed by session and requestId ({@link RequestKeys#scope(String, String)}).
 * <p>
 * It remembers the fingerprint of each request's question, so a requestId reused in the same session for a
 * different question is rejected at the door while a retry of the same question goes through, and the final answer
 * once it was forwarded to the browser, so a final answer published twice (a Kafka acknowledgement that arrived after
 * ai-service gave up waiting, then a redelivery) reaches the client once, and a client that missed it (disconnected
 * when it was forwarded) gets it back when it retries. In memory and per instance; entries expire
 * {@code app.dedup.ttl} after their last use.
 */
@Component
public class RequestTracker {

    /**
     * {@code fingerprint} is null when the gateway saw the answer but not the request (e.g. after a restart).
     * {@code answer} is the forwarded final answer, kept only if the question it answers was known when it arrived;
     * {@code answered} is also true when it was not kept.
     */
    private record Entry(String fingerprint, boolean answered, ChatResponse answer, Instant at) {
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
        Entry entry = requests.compute(RequestKeys.scope(sessionId, requestId), (key, previous) -> {
            if (previous == null || expired(previous, now)) {
                return new Entry(fingerprint, false, null, now);
            }
            if (previous.fingerprint() == null || previous.fingerprint().equals(fingerprint)) {
                return new Entry(fingerprint, previous.answered(), previous.answer(), now);
            }
            return previous;
        });
        return entry.fingerprint().equals(fingerprint);
    }

    /** True if the final answer of this request was already forwarded. */
    public boolean answered(String sessionId, String requestId) {
        Entry entry = requests.get(RequestKeys.scope(sessionId, requestId));
        return entry != null && entry.answered() && !expired(entry, clock.instant());
    }

    /**
     * The final answer already forwarded for this request, to give back to a client that retries it (call after a
     * successful {@link #claim}, which checked that the question is the same).
     */
    public Optional<ChatResponse> finalAnswer(String sessionId, String requestId) {
        Entry entry = requests.get(RequestKeys.scope(sessionId, requestId));
        return entry == null || expired(entry, clock.instant()) ? Optional.empty() : Optional.ofNullable(entry.answer());
    }

    /** Records that this final answer of the request was forwarded. */
    public void markAnswered(String sessionId, String requestId, ChatResponse answer) {
        Instant now = clock.instant();
        requests.compute(RequestKeys.scope(sessionId, requestId), (key, previous) -> {
            String fingerprint = previous == null || expired(previous, now) ? null : previous.fingerprint();
            // Without the question, a stored answer could be given back for a different one: keep only the flag.
            return new Entry(fingerprint, true, fingerprint != null ? answer : null, now);
        });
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
