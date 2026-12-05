package com.beanvisionary.common;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Event published by tool-service on {@link KafkaTopics#AI_TOOL_RESULTS} after handling a {@link ToolCallEvent}.
 *
 * @param requestId correlation id of the chat request
 * @param userId    user that sent the request (may be null)
 * @param sessionId WebSocket session the answer is delivered to
 * @param query     original user question
 * @param tool      tool name
 * @param args      arguments that were (or would have been) sent to the tool
 * @param status    outcome of the call
 * @param result    structured tool output, empty unless {@code status == SUCCESS}
 * @param error     human readable reason when the call was rejected or failed
 * @param latencyMs time spent calling the MCP server
 * @param sources   ids of the documents retrieved for the request
 * @param ts        creation time
 */
public record ToolResultEvent(
        String requestId,
        String userId,
        String sessionId,
        String query,
        String tool,
        Map<String, Object> args,
        Status status,
        Map<String, Object> result,
        String error,
        long latencyMs,
        List<String> sources,
        Instant ts
) {
    public enum Status { SUCCESS, REJECTED, ERROR }

    public ToolResultEvent {
        args = args == null ? Map.of() : args;
        result = result == null ? Map.of() : result;
        sources = sources == null ? List.of() : List.copyOf(sources);
    }

    public static ToolResultEvent of(ToolCallEvent call, Status status, Map<String, Object> result,
                                     String error, long latencyMs) {
        return new ToolResultEvent(call.requestId(), call.userId(), call.sessionId(), call.query(), call.tool(),
                call.args(), status, result, error, latencyMs, call.sources(), Instant.now());
    }
}
