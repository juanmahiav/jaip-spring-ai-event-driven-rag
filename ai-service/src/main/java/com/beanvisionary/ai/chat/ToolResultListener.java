package com.beanvisionary.ai.chat;

import com.beanvisionary.common.RequestKeys;
import com.beanvisionary.common.ToolCall;
import com.beanvisionary.common.ToolResultEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

import java.util.List;

import static com.beanvisionary.common.KafkaTopics.AI_TOOL_RESULTS;

/**
 * Consumes tool results and publishes the final answer.
 * <p>
 * All the context needed (user, session, question, sources) travels in the event. A result is marked as handled only
 * after Kafka acknowledged the final answer: if publishing fails the listener throws, the record is redelivered and
 * the answer is published again, while a redelivery after success is ignored. The question is part of the key, as in
 * the request deduplication: a requestId reused later for another question is another request, and its result must
 * not be ignored as a duplicate of the first one.
 */
@Service
public class ToolResultListener {

    private static final Logger log = LoggerFactory.getLogger(ToolResultListener.class);

    private final ToolAnswerComposer composer;
    private final ResponsePublisher publisher;
    private final ProcessedRequests processed;

    public ToolResultListener(ToolAnswerComposer composer, ResponsePublisher publisher, ProcessedRequests processed) {
        this.composer = composer;
        this.publisher = publisher;
        this.processed = processed;
    }

    @KafkaListener(topics = AI_TOOL_RESULTS, groupId = "ai-service")
    public void onToolResult(ToolResultEvent result) {
        if (result.requestId() == null) {
            log.warn("Ignoring tool result without requestId");
            return;
        }
        String key = key(result);
        if (processed.isDone(key)) {
            log.info("Ignoring duplicate tool result for request {}", result.requestId());
            return;
        }
        String answer = composer.compose(result);
        publisher.answer(result.requestId(), result.userId(), result.sessionId(), answer,
                List.of(new ToolCall(result.tool(), result.args())), result.sources());
        processed.markDone(key);
        log.info("Request {} answered from tool {} ({})", result.requestId(), result.tool(), result.status());
    }

    /** {@code result:<sessionId>/<requestId>/<question fingerprint>}. */
    static String key(ToolResultEvent result) {
        return "result:" + RequestKeys.scope(result.sessionId(), result.requestId()) + "/"
                + RequestKeys.fingerprint(result.query());
    }
}
