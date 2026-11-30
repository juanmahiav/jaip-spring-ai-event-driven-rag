package com.beanvisionary.ai.chat;

import com.beanvisionary.common.ToolCall;
import com.beanvisionary.common.ToolResultEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static com.beanvisionary.common.KafkaTopics.AI_TOOL_RESULTS;

/**
 * Consumes tool results and publishes the final answer.
 * <p>
 * All the context needed (user, session, question, sources) travels in the event, so no per-request state is kept
 * here except a short-lived set of handled request ids that makes redelivered results idempotent.
 */
@Service
public class ToolResultListener {

    private static final Logger log = LoggerFactory.getLogger(ToolResultListener.class);

    private final ToolAnswerComposer composer;
    private final ResponsePublisher publisher;
    private final Duration dedupTtl;
    private final Map<String, Instant> handled = new ConcurrentHashMap<>();

    public ToolResultListener(ToolAnswerComposer composer, ResponsePublisher publisher,
                              @Value("${app.tools.dedup-ttl:1h}") Duration dedupTtl) {
        this.composer = composer;
        this.publisher = publisher;
        this.dedupTtl = dedupTtl;
    }

    @KafkaListener(topics = AI_TOOL_RESULTS, groupId = "ai-service")
    public void onToolResult(ToolResultEvent result) {
        if (result.requestId() == null || handled.putIfAbsent(result.requestId(), Instant.now()) != null) {
            log.info("Ignoring duplicate or invalid tool result for request {}", result.requestId());
            return;
        }
        String answer = composer.compose(result);
        publisher.answer(result.requestId(), result.userId(), result.sessionId(), answer,
                List.of(new ToolCall(result.tool(), result.args())), result.sources());
        log.info("Request {} answered from tool {} ({})", result.requestId(), result.tool(), result.status());
    }

    @Scheduled(fixedDelayString = "${app.tools.dedup-cleanup-interval:5m}")
    void evictExpired() {
        Instant threshold = Instant.now().minus(dedupTtl);
        handled.values().removeIf(t -> t.isBefore(threshold));
    }
}
