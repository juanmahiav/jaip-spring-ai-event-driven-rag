package com.beanvisionary.ai.chat;

import com.beanvisionary.common.ToolResultEvent;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ToolResultListenerTest {

    private final ToolAnswerComposer composer = mock(ToolAnswerComposer.class);
    private final ResponsePublisher publisher = mock(ResponsePublisher.class);
    private final ToolResultListener listener = new ToolResultListener(composer, publisher,
            new ProcessedRequests(Duration.ofHours(1)));

    private final ToolResultEvent result = new ToolResultEvent("r-1", "u-1", "s-1", "question", "lookupOrder",
            Map.of("orderId", "A1234"), ToolResultEvent.Status.SUCCESS, Map.of("found", true), null, 5, List.of(),
            Instant.now());

    @Test
    void aFailedPublicationIsRetriedOnRedeliveryAndASuccessfulOneIsNotRepeated() {
        when(composer.compose(any())).thenReturn("Order A1234 has shipped.");
        doThrow(new IllegalStateException("Kafka did not acknowledge"))
                .doNothing()
                .when(publisher).answer(anyString(), anyString(), anyString(), anyString(), anyList(), anyList());

        assertThatThrownBy(() -> listener.onToolResult(result)).isInstanceOf(IllegalStateException.class);
        listener.onToolResult(result);   // redelivery after the failure: publishes again
        listener.onToolResult(result);   // redelivery after success: ignored

        verify(publisher, times(2)).answer(eq("r-1"), eq("u-1"), eq("s-1"), eq("Order A1234 has shipped."),
                anyList(), anyList());
    }

    @Test
    void resultsWithTheSameRequestIdInTwoSessionsAreBothAnswered() {
        when(composer.compose(any())).thenReturn("Order A1234 has shipped.");
        ToolResultEvent otherSession = new ToolResultEvent("r-1", "u-2", "s-2", "question", "lookupOrder",
                Map.of("orderId", "A1234"), ToolResultEvent.Status.SUCCESS, Map.of("found", true), null, 5, List.of(),
                Instant.now());

        listener.onToolResult(result);
        listener.onToolResult(otherSession);

        verify(publisher).answer(eq("r-1"), eq("u-1"), eq("s-1"), anyString(), anyList(), anyList());
        verify(publisher).answer(eq("r-1"), eq("u-2"), eq("s-2"), anyString(), anyList(), anyList());
    }

    @Test
    void aRequestIdReusedForAnotherQuestionGetsItsOwnAnswer() {
        when(composer.compose(any())).thenReturn("Order A1234 has shipped.", "Order B5678 is pending.");
        ToolResultEvent laterQuestion = new ToolResultEvent("r-1", "u-1", "s-1", "another question", "lookupOrder",
                Map.of("orderId", "B5678"), ToolResultEvent.Status.SUCCESS, Map.of("found", true), null, 5, List.of(),
                Instant.now());

        listener.onToolResult(result);
        listener.onToolResult(laterQuestion);

        verify(publisher).answer(eq("r-1"), eq("u-1"), eq("s-1"), eq("Order A1234 has shipped."), anyList(), anyList());
        verify(publisher).answer(eq("r-1"), eq("u-1"), eq("s-1"), eq("Order B5678 is pending."), anyList(), anyList());
    }

    @Test
    void resultsWithoutRequestIdAreIgnored() {
        doNothing().when(publisher).answer(anyString(), anyString(), anyString(), anyString(), anyList(), anyList());
        listener.onToolResult(new ToolResultEvent(null, null, null, null, "lookupOrder", Map.of(),
                ToolResultEvent.Status.SUCCESS, Map.of(), null, 0, List.of(), Instant.now()));

        verify(publisher, times(0)).answer(any(), any(), any(), any(), anyList(), anyList());
    }
}
