package com.beanvisionary.gateway;

import com.beanvisionary.common.ChatResponse;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import static com.beanvisionary.common.KafkaTopics.AI_RESPONSES;

/**
 * Forwards answers from {@code ai.responses.v1} to the session's WebSocket topic.
 * <p>
 * ai-service publishes at least once: if a broker acknowledgement arrives after ai-service stopped waiting, the input
 * record is redelivered and the final answer is published again. The gateway forwards the final answer of a request
 * (session and requestId) once and drops later copies and any partial chunk that arrives after it. Records of one
 * request share a partition (key = requestId), so they are handled in order by one listener thread.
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
        boolean partial = resp.answer() != null && resp.answer().startsWith(ChatResponse.PARTIAL_PREFIX);
        if (resp.requestId() != null && requests.answered(sessionId, resp.requestId())) {
            log.info("Dropping a {} for request {}: its final answer was already delivered",
                    partial ? "partial chunk" : "repeated final answer", resp.requestId());
            meters.counter("gateway.responses.dropped", "kind", partial ? "partial" : "final").increment();
            return;
        }
        ws.convertAndSend("/topic/replies." + sessionId, resp);
        if (!partial && resp.requestId() != null) {
            requests.markAnswered(sessionId, resp.requestId());
        }
    }
}
