package com.beanvisionary.common;

/** Kafka topics and the type ids used in the {@code __TypeId__} header of each JSON record. */
public final class KafkaTopics {
    private KafkaTopics() {}

    public static final String AI_REQUESTS = "ai.requests.v1";
    public static final String AI_RESPONSES = "ai.responses.v1";
    public static final String AI_TOOL_CALLS = "ai.tool.calls.v1";
    public static final String AI_TOOL_RESULTS = "ai.tool.results.v1";
    public static final String AI_TOOL_AUDIT = "ai.tool.audit.v1";
}
