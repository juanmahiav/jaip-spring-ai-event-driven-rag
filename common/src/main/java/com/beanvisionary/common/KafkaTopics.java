package com.beanvisionary.common;

/**
 * Kafka topics. The version suffix changes whenever the record contract of a topic changes incompatibly: the tool
 * topics moved to v2 in 0.3.0 when their untyped maps became {@link ToolCallEvent} and {@link ToolResultEvent}.
 */
public final class KafkaTopics {
    private KafkaTopics() {}

    public static final String AI_REQUESTS = "ai.requests.v1";
    public static final String AI_RESPONSES = "ai.responses.v1";
    public static final String AI_TOOL_CALLS = "ai.tool.calls.v2";
    public static final String AI_TOOL_RESULTS = "ai.tool.results.v2";
    public static final String AI_TOOL_AUDIT = "ai.tool.audit.v1";
}
