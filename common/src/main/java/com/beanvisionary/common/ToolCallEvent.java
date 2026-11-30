package com.beanvisionary.common;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Event published by ai-service on {@link KafkaTopics#AI_TOOL_CALLS} when the model asks for a tool.
 * <p>
 * It carries the conversation identifiers and the original query so the tool result can be turned into a
 * final answer without keeping per-request state in memory.
 *
 * @param requestId correlation id of the chat request
 * @param userId    user that sent the request (may be null)
 * @param sessionId WebSocket session the answer is delivered to
 * @param query     original user question
 * @param tool      tool name as published by the MCP server
 * @param args      arguments proposed by the model
 * @param sources   ids of the documents retrieved for the request (RAG traceability)
 * @param ts        creation time
 */
public record ToolCallEvent(
        String requestId,
        String userId,
        String sessionId,
        String query,
        String tool,
        Map<String, Object> args,
        List<String> sources,
        Instant ts
) {
    public ToolCallEvent {
        args = args == null ? Map.of() : Map.copyOf(args);
        sources = sources == null ? List.of() : List.copyOf(sources);
    }
}
