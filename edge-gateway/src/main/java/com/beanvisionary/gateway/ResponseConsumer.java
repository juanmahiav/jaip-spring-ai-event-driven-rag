package com.beanvisionary.gateway;

import com.beanvisionary.common.ChatResponse;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.util.Locale;

import static com.beanvisionary.common.KafkaTopics.AI_RESPONSES;

/**
 * Forwards answers from {@code ai.responses.v1} to the session's WebSocket topic.
 * <p>
 * ai-service publishes at least once: if a broker acknowledgement arrives after ai-service stopped waiting, the input
 * record is redelivered and the final answer is published again. The gateway forwards the final answer of a request
 * (session and requestId) once and drops later copies and any partial chunk that arrives after it. Records of one
 * request share a partition (key = requestId), so they are handled in order by one listener thread.
 * <p>
 * Events are classified by their {@code kind} ({@link ChatResponse#effectiveKind()}), not by the answer text. A
 * rejection (the requestId is already bound to another question) is always forwarded and does not complete the
 * request: the answer of the question first accepted under that id may still arrive, e.g. after a gateway restart
 * that forgot the original claim.
 */
@Service
public class ResponseConsumer {

    private static final Logger log = LoggerFactory.getLogger(ResponseConsumer.class);

    private final SimpMessagingTemplate ws;
    private final RequestTracker requests;
    private final MeterRegistry meters;

    public ResponseConsumer(SimpMessagingTemplate ws, RequestTracker requests, MeterRegistry meters) {
        this.ws = ws;
        this.requests = requests;
        this.meters = meters;
    }

    @KafkaListener(topics = AI_RESPONSES, groupId = "edge-gateway")
    public void forward(ChatResponse resp) {
        String sessionId = resp.sessionId() != null ? resp.sessionId() : "default";
        ChatResponse.Kind kind = resp.effectiveKind();
        if (kind != ChatResponse.Kind.REJECTED && resp.requestId() != null
                && requests.answered(sessionId, resp.requestId())) {
            log.info("Dropping a {} for request {}: its final answer was already delivered",
                    kind == ChatResponse.Kind.PARTIAL ? "partial chunk" : "repeated final answer", resp.requestId());
            meters.counter("gateway.responses.dropped", "kind", kind.name().toLowerCase(Locale.ROOT)).increment();
            return;
        }
        ws.convertAndSend("/topic/replies." + sessionId, resp);
        if (kind == ChatResponse.Kind.FINAL && resp.requestId() != null) {
            requests.markAnswered(sessionId, resp.requestId(), resp);
        }
    }
}
