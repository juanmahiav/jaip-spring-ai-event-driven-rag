package com.beanvisionary.ai.chat;

import com.beanvisionary.common.ChatResponse;
import com.beanvisionary.common.ToolCall;
import com.beanvisionary.common.ToolCallEvent;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

import static com.beanvisionary.common.KafkaTopics.AI_RESPONSES;
import static com.beanvisionary.common.KafkaTopics.AI_TOOL_CALLS;

/** Publishes answers and tool calls; every record is keyed by requestId. */
@Component
public class ResponsePublisher {

    private final KafkaTemplate<String, Object> kafka;

    public ResponsePublisher(KafkaTemplate<String, Object> kafka) {
        this.kafka = kafka;
    }

    public void partial(String requestId, String userId, String sessionId, String delta) {
        kafka.send(AI_RESPONSES, requestId, ChatResponse.partial(requestId, userId, sessionId, delta));
    }

    public void answer(String requestId, String userId, String sessionId, String answer,
                       List<ToolCall> toolCalls, List<String> citations) {
        kafka.send(AI_RESPONSES, requestId,
                ChatResponse.finalAnswer(requestId, userId, sessionId, answer, toolCalls, citations));
    }

    public void toolCall(ToolCallEvent event) {
        kafka.send(AI_TOOL_CALLS, event.requestId(), event);
    }
}
