package com.beanvisionary.gateway;

import com.beanvisionary.common.ChatRequest;
import com.beanvisionary.common.ChatResponse;
import com.beanvisionary.common.KafkaTopics;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ChatIngestControllerTest {

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, Object> kafka = mock(KafkaTemplate.class);
    private final RequestTracker requests = new RequestTracker(Duration.ofHours(1));
    private final ChatIngestController controller = new ChatIngestController(kafka, requests, 50, Duration.ofSeconds(1));

    @Test
    void validRequestsArePublishedAndAccepted() {
        when(kafka.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        ResponseEntity<ChatIngestController.IngestResponse> response = controller.ingest(
                new ChatIngestController.IngestRequest("req-1", "user-1", "session-1", "  What is the refund policy? ", null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody().subscription()).isEqualTo("/topic/replies.session-1");
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(kafka).send(eq(KafkaTopics.AI_REQUESTS), eq("req-1"), event.capture());
        assertThat(((ChatRequest) event.getValue()).query()).isEqualTo("What is the refund policy?");
    }

    @Test
    void aRetryIsPublishedAgainButAReusedIdForAnotherQuestionIsRejected() {
        when(kafka.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        controller.ingest(new ChatIngestController.IngestRequest("req-7", null, "session-1", "Refund policy?", null));
        ResponseEntity<ChatIngestController.IngestResponse> retry = controller.ingest(
                new ChatIngestController.IngestRequest("req-7", null, "session-1", " Refund policy? ", null));
        ResponseEntity<ChatIngestController.IngestResponse> reused = controller.ingest(
                new ChatIngestController.IngestRequest("req-7", null, "session-1", "Shipping costs?", null));
        ResponseEntity<ChatIngestController.IngestResponse> otherSession = controller.ingest(
                new ChatIngestController.IngestRequest("req-7", null, "session-2", "Shipping costs?", null));

        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(reused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(reused.getBody().status()).isEqualTo("REJECTED_REQUEST_ID_REUSED");
        assertThat(otherSession.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verify(kafka, times(3)).send(eq(KafkaTopics.AI_REQUESTS), eq("req-7"), any());
    }

    @Test
    void aRetryOfAnAnsweredRequestGetsTheAnswerBackInsteadOfWaiting() {
        // The client was disconnected when the final answer was forwarded; ai-service would ignore the retry.
        when(kafka.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        controller.ingest(new ChatIngestController.IngestRequest("req-8", null, "session-1", "Refund policy?", null));
        ChatResponse answer = ChatResponse.finalAnswer("req-8", null, "session-1", "Refunds within 30 days.", List.of(),
                List.of("doc:refund-policy"));
        requests.markAnswered("session-1", "req-8", answer);

        ResponseEntity<ChatIngestController.IngestResponse> retry = controller.ingest(
                new ChatIngestController.IngestRequest("req-8", null, "session-1", "Refund policy?", null));
        ResponseEntity<ChatIngestController.IngestResponse> reused = controller.ingest(
                new ChatIngestController.IngestRequest("req-8", null, "session-1", "Shipping costs?", null));

        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(retry.getBody().status()).isEqualTo("ANSWERED");
        assertThat(retry.getBody().answer()).isEqualTo(answer);
        assertThat(reused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        verify(kafka, times(1)).send(eq(KafkaTopics.AI_REQUESTS), eq("req-8"), any());
    }

    @Test
    void onlyAnAnsweredResponseCarriesAnAnswer() {
        JsonMapper json = JsonMapper.builder().build();

        assertThat(json.writeValueAsString(new ChatIngestController.IngestResponse("r", "s", "/topic/replies.s", "QUEUED")))
                .doesNotContain("answer");
        assertThat(json.writeValueAsString(new ChatIngestController.IngestResponse("r", "s", "/topic/replies.s",
                "ANSWERED", ChatResponse.finalAnswer("r", null, "s", "ok", List.of(), List.of()))))
                .contains("\"answer\":{").contains("\"kind\":\"FINAL\"");
    }

    @Test
    void anAnswerSeenWithoutItsQuestionIsNotGivenBack() {
        // After a gateway restart the answer arrives for a claim the gateway forgot: it cannot tell which question
        // it answers, so a retry is published again rather than answered with it.
        when(kafka.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        requests.markAnswered("session-1", "req-9", ChatResponse.finalAnswer("req-9", null, "session-1",
                "Campaign cmp_42 is scheduled.", List.of(), List.of()));

        ResponseEntity<ChatIngestController.IngestResponse> retry = controller.ingest(
                new ChatIngestController.IngestRequest("req-9", null, "session-1", "Refund policy?", null));

        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(retry.getBody().answer()).isNull();
        assertThat(requests.answered("session-1", "req-9")).isTrue();
    }

    @Test
    void emptyAndOversizedQueriesAreRejectedBeforeKafka() {
        assertThat(controller.ingest(new ChatIngestController.IngestRequest(null, null, null, " ", null))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.ingest(new ChatIngestController.IngestRequest(null, null, null, "x".repeat(51), null))
                .getBody().status()).isEqualTo("REJECTED_QUERY_TOO_LONG");
        verifyNoInteractions(kafka);
    }

    @Test
    void invalidSessionIdsAreRejectedInsteadOfAnsweredOnAnotherTopic() {
        ResponseEntity<ChatIngestController.IngestResponse> response = controller.ingest(
                new ChatIngestController.IngestRequest("req-1", null, "abc/../admin*", "hello", null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().status()).isEqualTo("REJECTED_INVALID_SESSION_ID");
        assertThat(response.getBody().sessionId()).isNull();
        assertThat(response.getBody().subscription()).isNull();
        verifyNoInteractions(kafka);
    }

    @Test
    void invalidRequestIdsAreRejectedInsteadOfReplaced() {
        // A replaced id would make every retry of an unconfirmed send a new request.
        ResponseEntity<ChatIngestController.IngestResponse> response = controller.ingest(
                new ChatIngestController.IngestRequest("order 42?", null, "session-1", "hello", null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().status()).isEqualTo("REJECTED_INVALID_REQUEST_ID");
        assertThat(response.getBody().requestId()).isNull();
        verifyNoInteractions(kafka);
    }

    @Test
    void missingIdsGetAGeneratedRequestIdAndTheDefaultSession() {
        when(kafka.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        ResponseEntity<ChatIngestController.IngestResponse> response = controller.ingest(
                new ChatIngestController.IngestRequest(" ", null, null, "hello", null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody().sessionId()).isEqualTo("default");
        assertThat(response.getBody().subscription()).isEqualTo("/topic/replies.default");
        assertThat(response.getBody().requestId()).matches("[0-9a-f-]{36}");
    }

    @Test
    void unacknowledgedSendsAreReportedAsUnconfirmedWithTheRequestIdToRetry() {
        ChatIngestController fast = new ChatIngestController(kafka, new RequestTracker(Duration.ofHours(1)), 50,
                Duration.ofMillis(50));
        when(kafka.send(anyString(), anyString(), any())).thenReturn(new CompletableFuture<>());

        ResponseEntity<ChatIngestController.IngestResponse> response = fast.ingest(
                new ChatIngestController.IngestRequest("req-42", null, "s", "hello", null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        assertThat(response.getBody().status()).isEqualTo("UNCONFIRMED");
        assertThat(response.getBody().requestId()).isEqualTo("req-42");
    }

    @Test
    void anInterruptedWaitIsUnconfirmedNotUnavailable() {
        // The record is already with the producer: answering 503 would tell the client it was not sent.
        when(kafka.send(anyString(), anyString(), any())).thenReturn(new CompletableFuture<>());

        Thread.currentThread().interrupt();
        ResponseEntity<ChatIngestController.IngestResponse> response;
        try {
            response = controller.ingest(new ChatIngestController.IngestRequest("req-7", null, "s", "hello", null));
        } finally {
            assertThat(Thread.interrupted()).as("the interrupt flag is kept").isTrue();
        }

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        assertThat(response.getBody().status()).isEqualTo("UNCONFIRMED");
        assertThat(response.getBody().requestId()).isEqualTo("req-7");
    }

    @Test
    void aSendThatFailsImmediatelyReturnsServiceUnavailableWithTheRequestId() {
        when(kafka.send(anyString(), anyString(), any()))
                .thenThrow(new KafkaException("Topic ai.requests.v1 not present in metadata after 5000 ms."));

        ResponseEntity<ChatIngestController.IngestResponse> response = controller.ingest(
                new ChatIngestController.IngestRequest("req-9", null, "s", "hello", null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().status()).isEqualTo("UNAVAILABLE");
        assertThat(response.getBody().requestId()).isEqualTo("req-9");
    }

    @Test
    void kafkaFailuresReturnServiceUnavailable() {
        when(kafka.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("down")));

        ResponseEntity<ChatIngestController.IngestResponse> response = controller.ingest(
                new ChatIngestController.IngestRequest(null, null, "s", "hello", null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().status()).isEqualTo("UNAVAILABLE");
    }
}
