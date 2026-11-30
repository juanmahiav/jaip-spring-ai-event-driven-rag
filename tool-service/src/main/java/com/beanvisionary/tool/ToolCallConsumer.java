package com.beanvisionary.tool;

import com.beanvisionary.common.ToolCallEvent;
import com.beanvisionary.common.ToolResultEvent;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.beanvisionary.common.KafkaTopics.AI_TOOL_CALLS;
import static com.beanvisionary.common.KafkaTopics.AI_TOOL_RESULTS;

/**
 * Consumes tool calls requested by the model and publishes their results. The listener waits for the broker to
 * acknowledge the result; if it does not, the call record is redelivered and the {@link ExecutionLedger} replays the
 * recorded result instead of running the tool again.
 */
@Service
public class ToolCallConsumer {

    private static final Logger log = LoggerFactory.getLogger(ToolCallConsumer.class);

    private final ToolExecutor executor;
    private final KafkaTemplate<String, Object> kafka;
    private final MeterRegistry meters;
    private final Duration publishTimeout;

    public ToolCallConsumer(ToolExecutor executor, KafkaTemplate<String, Object> kafka, MeterRegistry meters,
                            @Value("${app.kafka.publish-timeout:10s}") Duration publishTimeout) {
        this.executor = executor;
        this.kafka = kafka;
        this.meters = meters;
        this.publishTimeout = publishTimeout;
    }

    @KafkaListener(topics = AI_TOOL_CALLS, groupId = "tool-service")
    public void handle(ToolCallEvent call) {
        ToolResultEvent result = executor.execute(call);
        log.info("Tool {} for request {} -> {} ({} ms)", call.tool(), call.requestId(), result.status(), result.latencyMs());
        meters.counter("tool.calls", "tool", String.valueOf(call.tool()), "status", result.status().name()).increment();
        try {
            kafka.send(AI_TOOL_RESULTS, call.requestId(), result).get(publishTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while publishing the result of request " + call.requestId(), e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Kafka did not acknowledge the result of request " + call.requestId(), e);
        }
    }
}
