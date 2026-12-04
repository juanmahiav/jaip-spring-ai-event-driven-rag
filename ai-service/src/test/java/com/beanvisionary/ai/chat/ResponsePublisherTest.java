package com.beanvisionary.ai.chat;

import com.beanvisionary.ai.rag.RetrievalService;
import com.beanvisionary.ai.support.ScriptedChatModel;
import com.beanvisionary.ai.tools.McpToolDefinitions;
import com.beanvisionary.common.ChatRequest;
import com.beanvisionary.common.ChatResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.beanvisionary.common.KafkaTopics.AI_RESPONSES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Streaming chunks are best effort; final answers must be acknowledged. */
class ResponsePublisherTest {

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, Object> kafka = mock(KafkaTemplate.class);
    private final ResponsePublisher publisher = new ResponsePublisher(kafka, Duration.ofSeconds(1));

    @Test
    void aChunkThatCannotBeSentIsSkippedWithoutFailing() {
        when(kafka.send(eq(AI_RESPONSES), anyString(), any()))
                .thenThrow(new TimeoutException("no metadata within max.block.ms"))
                .thenReturn(CompletableFuture.failedFuture(new TimeoutException("delivery timed out")));

        assertThatCode(() -> publisher.partial("r-1", "u-1", "s-1", "Refunds ")).doesNotThrowAnyException();
        assertThatCode(() -> publisher.partial("r-1", "u-1", "s-1", "within 30 days")).doesNotThrowAnyException();
    }

    @Test
    void aFinalAnswerThatIsNotAcknowledgedFails() {
        when(kafka.send(eq(AI_RESPONSES), anyString(), any()))
                .thenReturn(CompletableFuture.failedFuture(new TimeoutException("delivery timed out")));

        assertThatThrownBy(() -> publisher.answer("r-1", "u-1", "s-1", "Refunds within 30 days.", List.of(), List.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("did not acknowledge the final answer for request r-1");
    }

    @Test
    void aRejectionIsPublishedAsSuchAndAcknowledged() {
        List<ChatResponse> sent = new CopyOnWriteArrayList<>();
        when(kafka.send(eq(AI_RESPONSES), anyString(), any())).thenAnswer(invocation -> {
            sent.add(invocation.getArgument(2));
            return CompletableFuture.completedFuture(mock(SendResult.class));
        });

        publisher.reject("r-1", "u-1", "s-1", "This request id was already used.");

        assertThat(sent).singleElement().satisfies(r -> {
            assertThat(r.kind()).isEqualTo(ChatResponse.Kind.REJECTED);
            assertThat(r.answer()).isEqualTo("This request id was already used.");
        });
    }

    @Test
    void lostChunksDoNotTurnTheAnswerIntoAModelError() {
        List<ChatResponse> finals = new CopyOnWriteArrayList<>();
        when(kafka.send(eq(AI_RESPONSES), anyString(), any())).thenAnswer(invocation -> {
            ChatResponse response = invocation.getArgument(2);
            if (response.kind() == ChatResponse.Kind.PARTIAL) {
                throw new TimeoutException("no metadata within max.block.ms");
            }
            finals.add(response);
            return CompletableFuture.completedFuture(mock(SendResult.class));
        });
        ScriptedChatModel model = new ScriptedChatModel();
        model.streamText("You have 30 days\n", "to request a full refund.");
        RetrievalService retrieval = mock(RetrievalService.class);
        when(retrieval.retrieve(anyString())).thenReturn(new RetrievalService.RetrievedContext(List.of()));
        McpToolDefinitions tools = mock(McpToolDefinitions.class);
        when(tools.definitions()).thenReturn(List.of());
        ChatOrchestrator orchestrator = new ChatOrchestrator(ChatClient.create(model), retrieval, tools, publisher,
                JsonMapper.builder().build(), new SimpleMeterRegistry(), new ProcessedRequests(Duration.ofHours(1)),
                ObservationRegistry.NOOP, Duration.ofSeconds(10), 8);

        orchestrator.handle(new ChatRequest("r-1", "u-1", "s-1", "How many days do I have to get a full refund?",
                Map.of(), Instant.now()));

        assertThat(finals).singleElement().extracting(ChatResponse::answer)
                .isEqualTo("You have 30 days\nto request a full refund.");
    }
}
