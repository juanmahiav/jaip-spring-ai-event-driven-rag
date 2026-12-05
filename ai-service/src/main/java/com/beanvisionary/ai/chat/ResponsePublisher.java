package com.beanvisionary.ai.chat;

import com.beanvisionary.common.ChatResponse;
import com.beanvisionary.common.ToolCall;
import com.beanvisionary.common.ToolCallEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.beanvisionary.common.KafkaTopics.AI_RESPONSES;
import static com.beanvisionary.common.KafkaTopics.AI_TOOL_CALLS;

/**
 * Publishes answers and tool calls; every record is keyed by requestId.
 * <p>
 * Final answers and tool calls wait for the broker acknowledgement and throw if it does not arrive, so the Kafka
 * listener fails and the input record is redelivered. Streaming chunks are fire-and-forget: a chunk that cannot be sent
 * is logged and skipped, because the final answer carries the whole text.
 */
@Component
public class ResponsePublisher {

    private static final Logger log = LoggerFactory.getLogger(ResponsePublisher.class);

    private final KafkaTemplate<String, Object> kafka;
    private final Duration publishTimeout;

    public ResponsePublisher(KafkaTemplate<String, Object> kafka,
                             @Value("${app.kafka.publish-timeout:10s}") Duration publishTimeout) {
        this.kafka = kafka;
        this.publishTimeout = publishTimeout;
    }

    /**
     * Publishes a streaming chunk without waiting. It never throws: a lost chunk must not end the stream, or the request
     * would be answered as a model failure although the model is still answering.
     */
    public void partial(String requestId, String userId, String sessionId, String delta) {
        try {
            kafka.send(AI_RESPONSES, requestId, ChatResponse.partial(requestId, userId, sessionId, delta))
                    .whenComplete((sent, error) -> {
                        if (error != null) {
                            log.warn("Streaming chunk for request {} not delivered: {}", requestId, error.toString());
                        }
                    });
        } catch (RuntimeException e) {
            log.warn("Streaming chunk for request {} not sent: {}", requestId, e.toString());
        }
    }

    /** Publishes the final answer and waits for the acknowledgement. */
    public void answer(String requestId, String userId, String sessionId, String answer,
                       List<ToolCall> toolCalls, List<String> citations) {
        confirm(kafka.send(AI_RESPONSES, requestId,
                ChatResponse.finalAnswer(requestId, userId, sessionId, answer, toolCalls, citations)),
                "final answer for request " + requestId);
    }

    /**
     * Publishes a rejection of the request and waits for the acknowledgement. Unlike a final answer, it does not
     * complete the request: the gateway forwards it without closing the request accepted under that id.
     */
    public void reject(String requestId, String userId, String sessionId, String reason) {
        confirm(kafka.send(AI_RESPONSES, requestId, ChatResponse.rejected(requestId, userId, sessionId, reason)),
                "rejection of request " + requestId);
    }

    /** Publishes a tool call and waits for the acknowledgement. */
    public void toolCall(ToolCallEvent event) {
        confirm(kafka.send(AI_TOOL_CALLS, event.requestId(), event), "tool call for request " + event.requestId());
    }

    private void confirm(CompletableFuture<?> send, String what) {
        try {
            send.get(publishTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while publishing the " + what, e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Kafka did not acknowledge the " + what, e);
        }
    }
}
