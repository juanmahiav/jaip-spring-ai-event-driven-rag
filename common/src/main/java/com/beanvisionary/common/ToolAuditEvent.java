package com.beanvisionary.common;

import java.time.Instant;
import java.util.Map;

/**
 * Audit record written by tool-service for every tool call it receives, executed or not. It is logged as one JSON
 * line (logger {@code tool-audit}) and published on {@link KafkaTopics#AI_TOOL_AUDIT}.
 *
 * @param timestamp when the decision was taken
 * @param requestId correlation id of the chat request
 * @param userId    user that sent the request
 * @param sessionId session of the request
 * @param traceId   distributed trace id, to jump from the audit record to the trace
 * @param tool      tool requested by the model
 * @param arguments arguments proposed by the model
 * @param decision  policy decision: allowed, unknown_tool, not_allowlisted, unexpected_arguments, schema_violation
 * @param status    final outcome
 * @param result    tool output (empty unless the call succeeded)
 * @param error     reason for a rejection or failure
 * @param latencyMs time spent calling the MCP server
 */
public record ToolAuditEvent(
        Instant timestamp,
        String requestId,
        String userId,
        String sessionId,
        String traceId,
        String tool,
        Map<String, Object> arguments,
        String decision,
        ToolResultEvent.Status status,
        Map<String, Object> result,
        String error,
        long latencyMs
) {
}
