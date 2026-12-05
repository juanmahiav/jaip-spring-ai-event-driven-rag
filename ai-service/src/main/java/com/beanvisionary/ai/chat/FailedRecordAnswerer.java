package com.beanvisionary.ai.chat;

import com.beanvisionary.common.ChatRequest;
import com.beanvisionary.common.RequestKeys;
import com.beanvisionary.common.ToolCall;
import com.beanvisionary.common.ToolResultEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * Last step for a record that still fails after the listener retries ({@code app.kafka.retry.*}): instead of skipping
 * it silently and leaving the user waiting, it publishes a final answer and marks the request or tool result as
 * handled, like any other final answer.
 * <ul>
 *   <li>A chat request gets an apology. Whether a tool call was already published is unknown, so the answer asks to
 *   check before repeating an action. A request whose id is already bound to another question gets the rejection
 *   instead, which does not complete the other question's request.</li>
 *   <li>A tool result gets its answer without the second model pass ({@link ToolAnswerComposer#composeWithoutModel}):
 *   the tool did run.</li>
 * </ul>
 * Best effort: when Kafka itself is failing this publication usually fails too, and the record is only logged.
 */
@Component
public class FailedRecordAnswerer implements ConsumerRecordRecoverer {

    private static final Logger log = LoggerFactory.getLogger(FailedRecordAnswerer.class);
    static final String FAILED_REQUEST_ANSWER = "Sorry, this question could not be answered because of an internal "
            + "error. If it asked for an action, check whether the action ran before asking again.";

    private final ResponsePublisher publisher;
    private final ToolAnswerComposer composer;
    private final ProcessedRequests processed;

    public FailedRecordAnswerer(ResponsePublisher publisher, ToolAnswerComposer composer, ProcessedRequests processed) {
        this.publisher = publisher;
        this.composer = composer;
        this.processed = processed;
    }

    @Override
    public void accept(ConsumerRecord<?, ?> record, Exception exception) {
        log.error("Giving up on record {}-{}@{} after the retries: {}", record.topic(), record.partition(),
                record.offset(), exception.toString());
        try {
            switch (record.value()) {
                case ChatRequest request when request.requestId() != null -> answerFailed(request);
                case ToolResultEvent result when result.requestId() != null -> {
                    publisher.answer(result.requestId(), result.userId(), result.sessionId(),
                            composer.composeWithoutModel(result), List.of(new ToolCall(result.tool(), result.args())),
                            result.sources());
                    processed.markDone(ToolResultListener.key(result));
                    log.warn("Request {} answered from tool {} without the model", result.requestId(), result.tool());
                }
                case null, default -> log.warn("Nothing to answer for this record; it is skipped");
            }
        } catch (RuntimeException e) {
            log.error("The failure answer could not be published either; the request is left unanswered: {}",
                    e.toString());
        }
    }

    private void answerFailed(ChatRequest request) {
        String key = ChatOrchestrator.key(request);
        String fingerprint = RequestKeys.fingerprint(request.query());
        Optional<String> previous = processed.fingerprint(key);
        if (previous.isPresent() && !previous.get().equals(fingerprint)) {
            // The id is bound to another question, whose answer may still be on its way: only its rejection failed.
            // A final answer here would complete that request in the gateway and hide its real answer.
            publisher.reject(request.requestId(), request.userId(), request.sessionId(),
                    ChatOrchestrator.REUSED_ID_ANSWER);
            log.warn("Request {} rejected as a reused id after the retries", request.requestId());
        } else if (previous.isPresent()) {
            log.info("Request {} was already answered; nothing to publish", request.requestId());
        } else {
            publisher.answer(request.requestId(), request.userId(), request.sessionId(), FAILED_REQUEST_ANSWER,
                    List.of(), List.of());
            processed.markDone(key, fingerprint);
            log.warn("Request {} answered with the failure notice", request.requestId());
        }
    }
}
