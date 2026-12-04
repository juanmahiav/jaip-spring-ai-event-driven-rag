package com.beanvisionary.ai;

import com.beanvisionary.ai.support.HashingEmbeddingModel;
import com.beanvisionary.ai.support.ScriptedChatModel;
import com.beanvisionary.ai.support.TopicProbe;
import com.beanvisionary.ai.tools.DefinitionOnlyToolCallback;
import com.beanvisionary.ai.tools.McpToolDefinitions;
import com.beanvisionary.common.ChatRequest;
import com.beanvisionary.common.ChatResponse;
import com.beanvisionary.common.KafkaTopics;
import com.beanvisionary.common.ToolCallEvent;
import com.beanvisionary.common.ToolResultEvent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.qdrant.QdrantContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ai-service against real Kafka and Qdrant (Testcontainers). The LLM is a scripted test double and embeddings are
 * deterministic, so the test is fast and does not need Ollama. The MCP discovery is mocked.
 */
@Testcontainers
@SpringBootTest(properties = {
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.mcp.client.enabled=false",
        "spring.ai.vectorstore.qdrant.initialize-schema=true",
        "spring.ai.vectorstore.qdrant.collection-name=it_docs",
        "app.rag.similarity-threshold=0.1",
        "app.rag.query-prefix=",
        "app.kafka.retry.initial-backoff=100ms",
        "app.kafka.retry.max-backoff=200ms"
})
class AiServiceIntegrationTest {

    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.4.0");

    @Container
    @ServiceConnection
    static QdrantContainer qdrant = new QdrantContainer("qdrant/qdrant:v1.18.2");

    @TestConfiguration
    static class TestModels {
        @Bean
        ScriptedChatModel chatModel() {
            return new ScriptedChatModel();
        }

        @Bean
        EmbeddingModel embeddingModel() {
            return new HashingEmbeddingModel();
        }
    }

    @MockitoBean
    McpToolDefinitions toolDefinitions;

    @Autowired
    ScriptedChatModel model;
    @Autowired
    VectorStore vectorStore;
    @Autowired
    KafkaTemplate<String, Object> kafkaTemplate;

    private static boolean seeded;

    @BeforeAll
    static void containersUp() {
        assertThat(kafka.isRunning()).isTrue();
    }

    @BeforeEach
    void setUp() {
        model.reset();
        when(toolDefinitions.definitions()).thenReturn(List.of(definition("checkSanctionsList"), definition("lookupOrder")));
        if (!seeded) {
            vectorStore.add(List.of(
                    new Document(UUID.nameUUIDFromBytes("doc:refund-policy".getBytes()).toString(),
                            "Refund policy: customers can request a full refund within 30 days of delivery.",
                            Map.of("source_id", "doc:refund-policy")),
                    new Document(UUID.nameUUIDFromBytes("doc:brewing".getBytes()).toString(),
                            "Brewing guide: pour-over uses one gram of coffee per sixteen grams of water.",
                            Map.of("source_id", "doc:brewing"))));
            seeded = true;
        }
    }

    @Test
    void answersFromRetrievedContextAndCitesTheSources() {
        model.streamText("You can get a full refund ", "within 30 days of delivery.");
        String requestId = send("How many days do customers have to request a full refund?");

        try (TopicProbe responses = new TopicProbe(kafka.getBootstrapServers(), KafkaTopics.AI_RESPONSES)) {
            ChatResponse answer = responses.await(ChatResponse.class,
                    r -> r.requestId().equals(requestId) && !r.answer().startsWith(ChatResponse.PARTIAL_PREFIX),
                    Duration.ofSeconds(30));

            assertThat(answer.answer()).isEqualTo("You can get a full refund within 30 days of delivery.");
            assertThat(answer.citations()).first().isEqualTo("doc:refund-policy");
            assertThat(answer.toolCalls()).isEmpty();
            assertThat(answer.sessionId()).isEqualTo("session-it");
        }
        String system = model.prompts().getFirst().getSystemMessage().getText();
        assertThat(system).contains("[doc:refund-policy]").contains("full refund within 30 days");
    }

    @Test
    void toolCallsProposedByTheModelArePublishedNotExecuted() {
        model.streamToolCall("checkSanctionsList", "{\"name\":\"John Danger\"}");
        String requestId = send("Is John Danger on the sanctions list?");

        try (TopicProbe calls = new TopicProbe(kafka.getBootstrapServers(), KafkaTopics.AI_TOOL_CALLS)) {
            ToolCallEvent call = calls.await(ToolCallEvent.class, c -> c.requestId().equals(requestId), Duration.ofSeconds(30));

            assertThat(call.tool()).isEqualTo("checkSanctionsList");
            assertThat(call.args()).containsEntry("name", "John Danger");
            assertThat(call.sessionId()).isEqualTo("session-it");
            assertThat(call.query()).isEqualTo("Is John Danger on the sanctions list?");
        }
        // The model saw the tool definitions discovered from MCP.
        var options = (ToolCallingChatOptions) model.prompts().getFirst().getOptions();
        assertThat(options.getToolCallbacks()).extracting(t -> t.getToolDefinition().name())
                .containsExactlyInAnyOrder("checkSanctionsList", "lookupOrder");
    }

    @Test
    void nullOptionalArgumentsFromTheModelStillProduceAToolCall() {
        model.streamToolCall("lookupOrder", "{\"orderId\":\"A1234\",\"note\":null}");
        String requestId = send("Where is order A1234?");

        try (TopicProbe calls = new TopicProbe(kafka.getBootstrapServers(), KafkaTopics.AI_TOOL_CALLS)) {
            ToolCallEvent call = calls.await(ToolCallEvent.class, c -> c.requestId().equals(requestId), Duration.ofSeconds(30));

            assertThat(call.args()).containsEntry("orderId", "A1234").containsEntry("note", null);
        }
    }

    @Test
    void sanctionsResultsProduceADeterministicVerdictWithoutAnotherModelCall() {
        String requestId = "tool-" + UUID.randomUUID();
        kafkaTemplate.send(KafkaTopics.AI_TOOL_RESULTS, requestId, new ToolResultEvent(requestId, "user-it", "session-it",
                "Is John Danger sanctioned?", "checkSanctionsList", Map.of("name", "John Danger"),
                ToolResultEvent.Status.SUCCESS, Map.of("name", "John Danger", "match", true, "score", 1.0, "rule", "exact"),
                null, 12, List.of("doc:sanctions-procedure"), Instant.now()));

        try (TopicProbe responses = new TopicProbe(kafka.getBootstrapServers(), KafkaTopics.AI_RESPONSES)) {
            ChatResponse answer = responses.await(ChatResponse.class, r -> r.requestId().equals(requestId), Duration.ofSeconds(30));

            assertThat(answer.answer()).startsWith("**SANCTIONS MATCH FOUND** for 'John Danger'");
            assertThat(answer.toolCalls()).extracting(t -> t.name()).containsExactly("checkSanctionsList");
            assertThat(answer.citations()).containsExactly("doc:sanctions-procedure");
        }
        assertThat(model.prompts()).isEmpty();
    }

    @Test
    void otherToolResultsAreSummarisedByASecondModelPass() {
        model.callText("Order A1234 has been shipped.");
        String requestId = "tool-" + UUID.randomUUID();
        kafkaTemplate.send(KafkaTopics.AI_TOOL_RESULTS, requestId, new ToolResultEvent(requestId, "user-it", "session-it",
                "Where is order A1234?", "lookupOrder", Map.of("orderId", "A1234"), ToolResultEvent.Status.SUCCESS,
                Map.of("orderId", "A1234", "found", true, "order", Map.of("status", "SHIPPED")), null, 8, List.of(), Instant.now()));

        try (TopicProbe responses = new TopicProbe(kafka.getBootstrapServers(), KafkaTopics.AI_RESPONSES)) {
            ChatResponse answer = responses.await(ChatResponse.class, r -> r.requestId().equals(requestId), Duration.ofSeconds(30));
            assertThat(answer.answer()).isEqualTo("Order A1234 has been shipped.");
        }
        assertThat(model.prompts().getFirst().getUserMessage().getText()).contains("\"status\":\"SHIPPED\"");
    }

    @Test
    void aRetriedRequestWithTheSameIdIsAnsweredOnce() {
        model.streamText("Refunds are possible within 30 days.");
        String requestId = send("What is the refund policy?");

        try (TopicProbe responses = new TopicProbe(kafka.getBootstrapServers(), KafkaTopics.AI_RESPONSES)) {
            responses.await(ChatResponse.class, r -> r.requestId().equals(requestId)
                    && !r.answer().startsWith(ChatResponse.PARTIAL_PREFIX), Duration.ofSeconds(30));
            send(requestId, "What is the refund policy?");   // client retry, e.g. after a 504 UNCONFIRMED

            List<ChatResponse> finals = responses.all(ChatResponse.class, r -> r.requestId().equals(requestId)
                    && !r.answer().startsWith(ChatResponse.PARTIAL_PREFIX), Duration.ofSeconds(3));
            assertThat(finals).hasSize(1);
        }
        assertThat(model.prompts()).hasSize(1);
    }

    @Test
    void requestIdsAreScopedBySessionAndAReusedIdIsRejected() {
        model.streamText("Refunds are possible within 30 days.");
        model.streamText("Use one gram of coffee per sixteen grams of water.");
        String requestId = "req-" + UUID.randomUUID();

        try (TopicProbe responses = new TopicProbe(kafka.getBootstrapServers(), KafkaTopics.AI_RESPONSES)) {
            send(requestId, "session-a", "What is the refund policy?");
            responses.await(ChatResponse.class, r -> r.requestId().equals(requestId) && r.sessionId().equals("session-a")
                    && !r.answer().startsWith(ChatResponse.PARTIAL_PREFIX), Duration.ofSeconds(30));
            // Same id from another session: a different request, answered normally.
            send(requestId, "session-b", "How much coffee for a pour-over?");
            ChatResponse other = responses.await(ChatResponse.class, r -> r.requestId().equals(requestId)
                    && r.sessionId().equals("session-b") && !r.answer().startsWith(ChatResponse.PARTIAL_PREFIX),
                    Duration.ofSeconds(30));
            assertThat(other.answer()).contains("sixteen grams");
            // Same id and session with another question: rejected explicitly, the model is not called.
            send(requestId, "session-a", "How much coffee for a pour-over?");
            List<ChatResponse> finals = responses.all(ChatResponse.class, r -> r.requestId().equals(requestId)
                    && r.sessionId().equals("session-a") && !r.answer().startsWith(ChatResponse.PARTIAL_PREFIX),
                    Duration.ofSeconds(5));
            assertThat(finals).hasSize(2);
            assertThat(finals.getLast().answer()).contains("already used in this session for a different question");
        }
        assertThat(model.prompts()).hasSize(2);
    }

    @Test
    void modelOutagesProduceAnExplicitAnswerThatIsFinal() {
        model.streamError();
        String requestId = send("What is the refund policy?");

        try (TopicProbe responses = new TopicProbe(kafka.getBootstrapServers(), KafkaTopics.AI_RESPONSES)) {
            ChatResponse answer = responses.await(ChatResponse.class, r -> r.requestId().equals(requestId), Duration.ofSeconds(30));
            assertThat(answer.answer()).contains("language model is not available");
            // The gateway already forwarded that answer, so a retry or a redelivery must not produce a second one.
            model.streamText("Refunds are accepted within 30 days.");
            send(requestId, "What is the refund policy?");
            List<ChatResponse> finals = responses.all(ChatResponse.class, r -> r.requestId().equals(requestId)
                    && !r.answer().startsWith(ChatResponse.PARTIAL_PREFIX), Duration.ofSeconds(5));
            assertThat(finals).hasSize(1);
        }
        assertThat(model.prompts()).hasSize(1);
    }

    @Test
    void aRequestThatKeepsFailingIsRetriedAndThenGetsAFinalFailureAnswer() {
        when(toolDefinitions.definitions()).thenThrow(new IllegalStateException("unexpected failure"));
        String requestId = send("What is the refund policy?");

        try (TopicProbe responses = new TopicProbe(kafka.getBootstrapServers(), KafkaTopics.AI_RESPONSES)) {
            ChatResponse answer = responses.await(ChatResponse.class, r -> r.requestId().equals(requestId), Duration.ofSeconds(30));
            assertThat(answer.answer()).contains("could not be answered because of an internal error");
            // Final like any other answer: a retry of the same request is ignored.
            send(requestId, "What is the refund policy?");
            List<ChatResponse> finals = responses.all(ChatResponse.class, r -> r.requestId().equals(requestId)
                    && !r.answer().startsWith(ChatResponse.PARTIAL_PREFIX), Duration.ofSeconds(5));
            assertThat(finals).hasSize(1);
        }
        verify(toolDefinitions, times(4)).definitions();
        assertThat(model.prompts()).isEmpty();
    }

    private String send(String query) {
        return send(UUID.randomUUID().toString(), query);
    }

    private String send(String requestId, String query) {
        return send(requestId, "session-it", query);
    }

    private String send(String requestId, String sessionId, String query) {
        kafkaTemplate.send(KafkaTopics.AI_REQUESTS, requestId,
                new ChatRequest(requestId, "user-it", sessionId, query, Map.of(), Instant.now()));
        return requestId;
    }

    private static ToolCallback definition(String name) {
        ToolDefinition definition = ToolDefinition.builder().name(name).description(name)
                .inputSchema("{\"type\":\"object\",\"properties\":{}}").build();
        return new DefinitionOnlyToolCallback(new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            @Override
            public String call(String toolInput) {
                throw new AssertionError("tools must not be executed by ai-service");
            }
        });
    }
}
