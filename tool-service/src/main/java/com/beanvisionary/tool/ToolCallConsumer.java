package com.beanvisionary.tool;

import com.beanvisionary.common.ToolCallEvent;
import com.beanvisionary.common.ToolResultEvent;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import static com.beanvisionary.common.KafkaTopics.AI_TOOL_CALLS;
import static com.beanvisionary.common.KafkaTopics.AI_TOOL_RESULTS;

/** Consumes tool calls requested by the model and publishes their results. */
@Service
public class ToolCallConsumer {

    private static final Logger log = LoggerFactory.getLogger(ToolCallConsumer.class);

    private final ToolExecutor executor;
    private final KafkaTemplate<String, Object> kafka;
    private final MeterRegistry meters;

    public ToolCallConsumer(ToolExecutor executor, KafkaTemplate<String, Object> kafka, MeterRegistry meters) {
        this.executor = executor;
        this.kafka = kafka;
        this.meters = meters;
    }

    @KafkaListener(topics = AI_TOOL_CALLS, groupId = "tool-service")
    public void handle(ToolCallEvent call) {
        ToolResultEvent result = executor.execute(call);
        log.info("Tool {} for request {} -> {} ({} ms)", call.tool(), call.requestId(), result.status(), result.latencyMs());
        meters.counter("tool.calls", "tool", String.valueOf(call.tool()), "status", result.status().name()).increment();
        kafka.send(AI_TOOL_RESULTS, call.requestId(), result);
    }
}
