package com.beanvisionary.ai.chat;

import com.beanvisionary.ai.rag.RetrievalService;
import com.beanvisionary.ai.support.ScriptedChatModel;
import com.beanvisionary.ai.tools.McpToolDefinitions;
import com.beanvisionary.common.ChatRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The model streams on another thread (as the Ollama client does); every partial answer must still be published
 * inside the Kafka listener's observation, so it belongs to the request's trace.
 */
class ChatOrchestratorTracingTest {

    @Test
    void partialAnswersArePublishedInsideTheListenerObservation() {
        ObservationRegistry observations = ObservationRegistry.create();
        observations.observationConfig().observationHandler(context -> true);
        ScriptedChatModel model = new ScriptedChatModel();
        model.streamText("Refunds are possible\n", "within 30 days\n", "of delivery.");
        RetrievalService retrieval = mock(RetrievalService.class);
        when(retrieval.retrieve(anyString())).thenReturn(new RetrievalService.RetrievedContext(List.of()));
        McpToolDefinitions tools = mock(McpToolDefinitions.class);
        when(tools.definitions()).thenReturn(List.of());
        ResponsePublisher publisher = mock(ResponsePublisher.class);
        List<String> currentAtPartial = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            Observation current = observations.getCurrentObservation();
            currentAtPartial.add(Thread.currentThread().getName() + "=" + (current == null ? "none" : current.getContext().getName()));
            return null;
        }).when(publisher).partial(anyString(), any(), any(), anyString());
        ChatOrchestrator orchestrator = new ChatOrchestrator(ChatClient.create(model), retrieval, tools, publisher,
                JsonMapper.builder().build(), new SimpleMeterRegistry(), new ProcessedRequests(Duration.ofHours(1)),
                observations, Duration.ofSeconds(10), 64);

        Observation listener = Observation.createNotStarted("spring.kafka.listener", observations).start();
        try {
            listener.scoped(() -> orchestrator.handle(new ChatRequest("r-1", "u-1", "s-1", "What is the refund policy?",
                    Map.of(), Instant.now())));
        } finally {
            listener.stop();
        }

        assertThat(currentAtPartial).hasSizeGreaterThanOrEqualTo(2)
                .allSatisfy(entry -> assertThat(entry).endsWith("=spring.kafka.listener"))
                .anySatisfy(entry -> assertThat(entry).doesNotStartWith("main="));
    }
}
