package com.beanvisionary.gateway;

import com.beanvisionary.common.ChatRequest;
import com.beanvisionary.common.ChatResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import static com.beanvisionary.common.KafkaTopics.AI_REQUESTS;

/**
 * Accepts a chat request, validates it and publishes it on {@value com.beanvisionary.common.KafkaTopics#AI_REQUESTS}.
 * The answer is delivered asynchronously on the WebSocket topic returned in {@code subscription}.
 * <p>
 * A send whose acknowledgement did not arrive in time, or whose wait was interrupted (e.g. on shutdown), is reported as
 * {@code UNCONFIRMED} (504, it may still be delivered) rather than as a failure, so the client can retry with the same
 * {@code requestId}: ai-service ignores requests it already answered, tool-service runs a tool at most once per request
 * and {@code launchCampaign} honours a persistent idempotency key. The limits of that guarantee are described in
 * {@code docs/modules/edge-gateway.md}. A retry of a request that was already answered gets that answer back
 * ({@code 200 ANSWERED}), so a client that missed it on the WebSocket does not wait forever.
 * <p>
 * A missing {@code requestId} is generated and a missing {@code sessionId} is {@code default}. An id that is present
 * but malformed is rejected rather than replaced: a replaced requestId would make every retry a new request, and a
 * replaced sessionId would send the answer to a topic the client is not subscribed to.
 */
@RestController
@RequestMapping("/api/chat")
public class ChatIngestController {

    private static final Logger logger = LoggerFactory.getLogger(ChatIngestController.class);
    private static final Pattern VALID_ID = Pattern.compile("^[a-zA-Z0-9_-]{1,64}$");
    static final String DEFAULT_SESSION = "default";

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final RequestTracker requests;
    private final int maxQueryLength;
    private final Duration sendTimeout;

    public ChatIngestController(KafkaTemplate<String, Object> kafkaTemplate, RequestTracker requests,
                                @Value("${app.chat.max-query-length:2000}") int maxQueryLength,
                                @Value("${app.chat.send-timeout:5s}") Duration sendTimeout) {
        this.kafkaTemplate = kafkaTemplate;
        this.requests = requests;
        this.maxQueryLength = maxQueryLength;
        this.sendTimeout = sendTimeout;
    }

    public record IngestRequest(String requestId, String userId, String sessionId, String query,
                                Map<String, Object> metadata) {
    }

    /** {@code answer} is set only with status {@code ANSWERED}: the final answer the request already got. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record IngestResponse(String requestId, String sessionId, String subscription, String status,
                                 ChatResponse answer) {

        IngestResponse(String requestId, String sessionId, String subscription, String status) {
            this(requestId, sessionId, subscription, status, null);
        }
    }

    @PostMapping
    public ResponseEntity<IngestResponse> ingest(@RequestBody IngestRequest body) {
        String sessionId = isBlank(body.sessionId()) ? DEFAULT_SESSION : body.sessionId();
        String requestId = isBlank(body.requestId()) ? UUID.randomUUID().toString() : body.requestId();
        if (!VALID_ID.matcher(sessionId).matches()) {
            logger.warn("Rejected a request with an invalid sessionId");
            return ResponseEntity.badRequest().body(new IngestResponse(null, null, null, "REJECTED_INVALID_SESSION_ID"));
        }
        String subscription = "/topic/replies." + sessionId;
        if (!VALID_ID.matcher(requestId).matches()) {
            logger.warn("Rejected a request with an invalid requestId in session {}", sessionId);
            return ResponseEntity.badRequest()
                    .body(new IngestResponse(null, sessionId, subscription, "REJECTED_INVALID_REQUEST_ID"));
        }

        if (body.query() == null || body.query().isBlank()) {
            return ResponseEntity.badRequest().body(new IngestResponse(requestId, sessionId, subscription, "REJECTED_EMPTY_QUERY"));
        }
        if (body.query().length() > maxQueryLength) {
            return ResponseEntity.badRequest().body(new IngestResponse(requestId, sessionId, subscription, "REJECTED_QUERY_TOO_LONG"));
        }

        String query = body.query().strip();
        if (!requests.claim(sessionId, requestId, query)) {
            logger.warn("Request id {} reused in session {} for a different question", requestId, sessionId);
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new IngestResponse(requestId, sessionId, subscription, "REJECTED_REQUEST_ID_REUSED"));
        }

        Optional<ChatResponse> answered = requests.finalAnswer(sessionId, requestId);
        if (answered.isPresent()) {
            // A retry of a request that was already answered, e.g. by a client that was disconnected when the answer
            // was forwarded: ai-service would ignore it, so the answer is given back instead of publishing again.
            logger.info("Request {} in session {} was already answered; returning its answer", requestId, sessionId);
            return ResponseEntity.ok(new IngestResponse(requestId, sessionId, subscription, "ANSWERED", answered.get()));
        }

        ChatRequest event = new ChatRequest(requestId, body.userId(), sessionId, query,
                body.metadata() != null ? body.metadata() : Map.of(), Instant.now());
        CompletableFuture<?> send;
        try {
            send = kafkaTemplate.send(AI_REQUESTS, requestId, event);
        } catch (RuntimeException e) {
            // Thrown before the record was handed to the producer (e.g. no broker metadata within max.block.ms):
            // it was not published.
            return unavailable(requestId, sessionId, subscription, e);
        }
        try {
            send.get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            logger.warn("Request {} not acknowledged within {}; it may still be delivered", requestId, sendTimeout);
            return unconfirmed(requestId, sessionId, subscription);
        } catch (InterruptedException e) {
            // The record was already handed to the producer, which may still deliver it: not a failure to report.
            Thread.currentThread().interrupt();
            logger.warn("Interrupted while waiting for the acknowledgement of request {}; it may still be delivered",
                    requestId);
            return unconfirmed(requestId, sessionId, subscription);
        } catch (ExecutionException e) {
            return unavailable(requestId, sessionId, subscription, e);
        }
        return ResponseEntity.accepted().body(new IngestResponse(requestId, sessionId, subscription, "QUEUED"));
    }

    private static ResponseEntity<IngestResponse> unconfirmed(String requestId, String sessionId, String subscription) {
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                .body(new IngestResponse(requestId, sessionId, subscription, "UNCONFIRMED"));
    }

    private static ResponseEntity<IngestResponse> unavailable(String requestId, String sessionId, String subscription,
                                                              Exception e) {
        logger.error("Could not publish request {}: {}", requestId, e.toString());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new IngestResponse(requestId, sessionId, subscription, "UNAVAILABLE"));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
