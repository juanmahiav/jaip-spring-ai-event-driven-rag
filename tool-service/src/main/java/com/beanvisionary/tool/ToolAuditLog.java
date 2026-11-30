package com.beanvisionary.tool;

import com.beanvisionary.common.ToolAuditEvent;
import com.beanvisionary.common.ToolCallEvent;
import com.beanvisionary.common.ToolResultEvent;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;

import static com.beanvisionary.common.KafkaTopics.AI_TOOL_AUDIT;

/**
 * Structured audit trail of tool calls: one JSON line per call on the {@code tool-audit} logger and the same record
 * on {@value com.beanvisionary.common.KafkaTopics#AI_TOOL_AUDIT}.
 * <p>
 * Records include the arguments and the result. In production these can contain personal data and should be
 * masked or access-controlled.
 */
@Component
public class ToolAuditLog {

    private static final Logger AUDIT = LoggerFactory.getLogger("tool-audit");

    private final KafkaTemplate<String, Object> kafka;
    private final JsonMapper jsonMapper;
    private final ObjectProvider<Tracer> tracer;

    public ToolAuditLog(KafkaTemplate<String, Object> kafka, JsonMapper jsonMapper, ObjectProvider<Tracer> tracer) {
        this.kafka = kafka;
        this.jsonMapper = jsonMapper;
        this.tracer = tracer;
    }

    public ToolAuditEvent record(ToolCallEvent call, String decision, ToolResultEvent result) {
        ToolAuditEvent event = new ToolAuditEvent(Instant.now(), call.requestId(), call.userId(), call.sessionId(),
                currentTraceId(), call.tool(), call.args(), decision, result.status(), result.result(), result.error(),
                result.latencyMs());
        AUDIT.info(jsonMapper.writeValueAsString(event));
        kafka.send(AI_TOOL_AUDIT, call.requestId(), event);
        return event;
    }

    private String currentTraceId() {
        Tracer t = tracer.getIfAvailable();
        Span span = t == null ? null : t.currentSpan();
        return span == null ? null : span.context().traceId();
    }
}
