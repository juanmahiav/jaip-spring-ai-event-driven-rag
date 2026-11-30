package com.beanvisionary.common;

import java.time.Instant;
import java.util.List;

/**
 * Event published on {@link KafkaTopics#AI_RESPONSES} and forwarded to the client over WebSocket.
 * <p>
 * Streaming chunks carry an {@code answer} prefixed with {@link #PARTIAL_PREFIX} and contain only the new text
 * (delta). The final message carries the complete answer, the tool calls that were executed and the ids of the
 * documents used as context ({@code citations}).
 */
public record ChatResponse(
        String requestId,
        String userId,
        String sessionId,
        String answer,
        List<ToolCall> toolCalls,
        List<String> citations,
        Instant ts
) {
    public static final String PARTIAL_PREFIX = "[partial]";

    public ChatResponse {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        citations = citations == null ? List.of() : List.copyOf(citations);
    }

    public static ChatResponse partial(String requestId, String userId, String sessionId, String delta) {
        return new ChatResponse(requestId, userId, sessionId, PARTIAL_PREFIX + delta, List.of(), List.of(), Instant.now());
    }

    public static ChatResponse finalAnswer(String requestId, String userId, String sessionId, String answer,
                                           List<ToolCall> toolCalls, List<String> citations) {
        return new ChatResponse(requestId, userId, sessionId, answer, toolCalls, citations, Instant.now());
    }
}
