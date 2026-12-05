package com.beanvisionary.gateway;

import com.beanvisionary.common.ChatResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import tools.jackson.databind.json.JsonMapper;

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
    void aFinalAnswerThatStartsWithThePartialPrefixCompletesTheRequest() {
        consumer.forward(answer("r-1", "s-1", "[partial] refunds are possible for unopened items."));
        consumer.forward(answer("r-1", "s-1", "[partial] refunds are possible for unopened items."));

        verify(ws, times(1)).convertAndSend(eq("/topic/replies.s-1"), any(Object.class));
        assertThat(meters.counter("gateway.responses.dropped", "kind", "final").count()).isEqualTo(1);
    }

    @Test
    void aRejectionDoesNotHideTheAnswerOfTheAcceptedRequest() {
        // After a gateway restart, another question with the same id reached ai-service, which rejected it before the
        // result of the campaign first accepted under that id arrived.
        consumer.forward(ChatResponse.rejected("r-1", "u", "s-1", "This request id was already used."));
        consumer.forward(answer("r-1", "s-1", "Campaign cmp_42 is scheduled."));
        consumer.forward(answer("r-1", "s-1", "Campaign cmp_42 is scheduled."));

        ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
        verify(ws, times(2)).convertAndSend(eq("/topic/replies.s-1"), sent.capture());
        assertThat(sent.getAllValues()).extracting(r -> ((ChatResponse) r).kind())
                .containsExactly(ChatResponse.Kind.REJECTED, ChatResponse.Kind.FINAL);
    }

    @Test
    void anEventWithoutKindIsClassifiedByThePrefix() {
        JsonMapper json = JsonMapper.builder().build();
        ChatResponse legacyChunk = json.readValue("""
                {"requestId":"r-1","sessionId":"s-1","answer":"[partial]Refunds ","toolCalls":[],"citations":[]}""",
                ChatResponse.class);

        consumer.forward(legacyChunk);
        consumer.forward(answer("r-1", "s-1", "Refunds are possible within 30 days."));

        verify(ws, times(2)).convertAndSend(eq("/topic/replies.s-1"), any(Object.class));
        assertThat(json.writeValueAsString(answer("r-1", "s-1", "ok")))
                .contains("\"kind\":\"FINAL\"").doesNotContain("effectiveKind");
    }

    @Test
    void theSameRequestIdInAnotherSessionIsForwarded() {
        consumer.forward(answer("r-1", "s-1", "first"));
        consumer.forward(answer("r-1", "s-2", "second"));

        verify(ws).convertAndSend(eq("/topic/replies.s-1"), any(Object.class));
        verify(ws).convertAndSend(eq("/topic/replies.s-2"), any(Object.class));
    }
}
