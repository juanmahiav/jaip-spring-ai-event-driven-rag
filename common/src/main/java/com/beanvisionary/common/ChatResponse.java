package com.beanvisionary.common;

import java.time.Instant;
import java.util.List;

/**
 * Event published on {@link KafkaTopics#AI_RESPONSES} and forwarded to the client over WebSocket.
 * <p>
 * {@code kind} says what the event is:
 * <ul>
 *   <li>{@link Kind#PARTIAL}: a streaming chunk with only the new text (delta). Its {@code answer} still starts with
 *   {@link #PARTIAL_PREFIX}, for clients that predate {@code kind}.</li>
 *   <li>{@link Kind#FINAL}: the complete answer, the tool calls that were executed and the ids of the documents used
 *   as context ({@code citations}). It completes the request.</li>
 *   <li>{@link Kind#REJECTED}: the request was not processed, because its requestId is already bound to another
 *   question in the session. It does not complete the request accepted under that id, whose answer may still come.</li>
 * </ul>
 * Events published before {@code kind} existed have none: {@link #effectiveKind()} classifies them by the prefix.
 */
public record ChatResponse(
        String requestId,
        String userId,
        String sessionId,
        String answer,
        List<ToolCall> toolCalls,
        List<String> citations,
        Instant ts,
        Kind kind
) {
    public static final String PARTIAL_PREFIX = "[partial]";

    public enum Kind { PARTIAL, FINAL, REJECTED }

    public ChatResponse {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        citations = citations == null ? List.of() : List.copyOf(citations);
    }

    public static ChatResponse partial(String requestId, String userId, String sessionId, String delta) {
        return new ChatResponse(requestId, userId, sessionId, PARTIAL_PREFIX + delta, List.of(), List.of(),
                Instant.now(), Kind.PARTIAL);
    }

    public static ChatResponse finalAnswer(String requestId, String userId, String sessionId, String answer,
                                           List<ToolCall> toolCalls, List<String> citations) {
        return new ChatResponse(requestId, userId, sessionId, answer, toolCalls, citations, Instant.now(), Kind.FINAL);
    }

    public static ChatResponse rejected(String requestId, String userId, String sessionId, String reason) {
        return new ChatResponse(requestId, userId, sessionId, reason, List.of(), List.of(), Instant.now(),
                Kind.REJECTED);
    }

    /**
     * {@code kind}, or for an event without one: {@code PARTIAL} if the answer starts with the partial prefix, else
     * {@code FINAL}.
     */
    public Kind effectiveKind() {
        if (kind != null) {
            return kind;
        }
        return answer != null && answer.startsWith(PARTIAL_PREFIX) ? Kind.PARTIAL : Kind.FINAL;
    }
}
