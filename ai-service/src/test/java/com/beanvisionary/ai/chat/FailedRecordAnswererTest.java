package com.beanvisionary.ai.chat;

import com.beanvisionary.common.ChatRequest;
import com.beanvisionary.common.KafkaTopics;
import com.beanvisionary.common.RequestKeys;
import com.beanvisionary.common.ToolResultEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FailedRecordAnswererTest {

    private final ResponsePublisher publisher = mock(ResponsePublisher.class);
    private final ToolAnswerComposer composer = mock(ToolAnswerComposer.class);
    private final ProcessedRequests processed = new ProcessedRequests(Duration.ofHours(1));
    private final FailedRecordAnswerer answerer = new FailedRecordAnswerer(publisher, composer, processed);

    private final ChatRequest request = new ChatRequest("r-1", "u-1", "s-1", "What is the refund policy?", Map.of(),
            Instant.now());
    private final ToolResultEvent result = new ToolResultEvent("r-2", "u-1", "s-1", "Where is order A1234?",
            "lookupOrder", Map.of("orderId", "A1234"), ToolResultEvent.Status.SUCCESS, Map.of("found", true), null, 5,
            List.of("doc:order-statuses"), Instant.now());

    @Test
    void aFailedRequestGetsAFinalFailureAnswerAndIsNotProcessedAgain() {
        answerer.accept(record(KafkaTopics.AI_REQUESTS, request), new IllegalStateException("boom"));

        verify(publisher).answer(eq("r-1"), eq("u-1"), eq("s-1"), eq(FailedRecordAnswerer.FAILED_REQUEST_ANSWER),
                eq(List.of()), eq(List.of()));
        assertThat(processed.fingerprint(ChatOrchestrator.key(request)))
                .contains(RequestKeys.fingerprint(request.query()));
    }

    @Test
    void aReusedIdWhoseRejectionFailedIsRejectedAgainNotAnswered() {
        // The id is bound to another question whose answer may still come: a final answer would hide it.
        processed.markDone(ChatOrchestrator.key(request), RequestKeys.fingerprint("Launch the spring campaign"));

        answerer.accept(record(KafkaTopics.AI_REQUESTS, request), new IllegalStateException("boom"));

        verify(publisher).reject("r-1", "u-1", "s-1", ChatOrchestrator.REUSED_ID_ANSWER);
        verify(publisher, never()).answer(any(), any(), any(), any(), anyList(), anyList());
        assertThat(processed.fingerprint(ChatOrchestrator.key(request)))
                .contains(RequestKeys.fingerprint("Launch the spring campaign"));
    }

    @Test
    void aFailedToolResultIsAnsweredWithoutTheModel() {
        when(composer.composeWithoutModel(result)).thenReturn("Result of lookupOrder: {\"found\":true}");

        answerer.accept(record(KafkaTopics.AI_TOOL_RESULTS, result), new IllegalStateException("boom"));

        verify(publisher).answer(eq("r-2"), eq("u-1"), eq("s-1"), eq("Result of lookupOrder: {\"found\":true}"),
                anyList(), eq(List.of("doc:order-statuses")));
        verify(composer, never()).compose(any());
        assertThat(processed.isDone(ToolResultListener.key(result))).isTrue();
    }

    @Test
    void anUnreadableRecordIsOnlyLogged() {
        answerer.accept(record(KafkaTopics.AI_REQUESTS, null), new IllegalStateException("deserialization failed"));

        verify(publisher, never()).answer(any(), any(), any(), any(), anyList(), anyList());
    }

    @Test
    void aFailureAnswerThatCannotBePublishedLeavesTheRequestUnmarked() {
        doThrow(new IllegalStateException("Kafka did not acknowledge"))
                .when(publisher).answer(anyString(), anyString(), anyString(), anyString(), anyList(), anyList());

        assertThatCode(() -> answerer.accept(record(KafkaTopics.AI_REQUESTS, request), new IllegalStateException("boom")))
                .doesNotThrowAnyException();
        assertThat(processed.isDone(ChatOrchestrator.key(request))).isFalse();
    }

    private static ConsumerRecord<String, Object> record(String topic, Object value) {
        return new ConsumerRecord<>(topic, 0, 42L, "key", value);
    }
}
