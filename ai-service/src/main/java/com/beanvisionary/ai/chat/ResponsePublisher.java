package com.beanvisionary.ai.chat;

import com.beanvisionary.common.ChatResponse;
import com.beanvisionary.common.ToolCall;
import com.beanvisionary.common.ToolCallEvent;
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
 * listener fails and the input record is redelivered. Streaming chunks are fire-and-forget.
 */
@Component
public class ResponsePublisher {

    private final KafkaTemplate<String, Object> kafka;
    private final Duration publishTimeout;

    public ResponsePublisher(KafkaTemplate<String, Object> kafka,
                             @Value("${app.kafka.publish-timeout:10s}") Duration publishTimeout) {
        this.kafka = kafka;
        this.publishTimeout = publishTimeout;
    }

    public void partial(String requestId, String userId, String sessionId, String delta) {
        kafka.send(AI_RESPONSES, requestId, ChatResponse.partial(requestId, userId, sessionId, delta));
    }

    /** Publishes the final answer and waits for the acknowledgement. */
    public void answer(String requestId, String userId, String sessionId, String answer,
                       List<ToolCall> toolCalls, List<String> citations) {
        confirm(kafka.send(AI_RESPONSES, requestId,
                ChatResponse.finalAnswer(requestId, userId, sessionId, answer, toolCalls, citations)),
                "final answer for request " + requestId);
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
