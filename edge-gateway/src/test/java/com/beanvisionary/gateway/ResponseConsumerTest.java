package com.beanvisionary.gateway;

import com.beanvisionary.common.ChatResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class ResponseConsumerTest {

    private final SimpMessagingTemplate ws = mock(SimpMessagingTemplate.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ResponseConsumer consumer = new ResponseConsumer(ws, new RequestTracker(Duration.ofHours(1)), meters);

    private static ChatResponse answer(String requestId, String sessionId, String text) {
        return ChatResponse.finalAnswer(requestId, "u", sessionId, text, List.of(), List.of());
    }

    @Test
    void aFinalAnswerPublishedTwiceIsForwardedOnce() {
        consumer.forward(ChatResponse.partial("r-1", "u", "s-1", "Refunds are "));
        consumer.forward(answer("r-1", "s-1", "Refunds are possible within 30 days."));
        // Redelivery after a late acknowledgement: the request is answered again.
        consumer.forward(ChatResponse.partial("r-1", "u", "s-1", "Refunds "));
        consumer.forward(answer("r-1", "s-1", "Refunds are possible within 30 days of delivery."));

        verify(ws, times(2)).convertAndSend(eq("/topic/replies.s-1"), any(Object.class));
        assertThat(meters.counter("gateway.responses.dropped", "kind", "final").count()).isEqualTo(1);
        assertThat(meters.counter("gateway.responses.dropped", "kind", "partial").count()).isEqualTo(1);
    }

    @Test
    void theSameRequestIdInAnotherSessionIsForwarded() {
        consumer.forward(answer("r-1", "s-1", "first"));
        consumer.forward(answer("r-1", "s-2", "second"));

        verify(ws).convertAndSend(eq("/topic/replies.s-1"), any(Object.class));
        verify(ws).convertAndSend(eq("/topic/replies.s-2"), any(Object.class));
    }
}
