package com.beanvisionary.ai.chat;

import com.beanvisionary.ai.rag.RetrievalService;
import com.beanvisionary.ai.rag.RetrievalService.RetrievedContext;
import com.beanvisionary.ai.tools.McpToolDefinitions;
import com.beanvisionary.common.ChatRequest;
import com.beanvisionary.common.PromptTemplates;
import com.beanvisionary.common.RequestKeys;
import com.beanvisionary.common.ToolCallEvent;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.beanvisionary.common.KafkaTopics.AI_REQUESTS;

/**
 * Handles a chat request: retrieves context (RAG), streams the model answer and, when the model asks for a tool,
 * publishes a {@link ToolCallEvent} instead of executing it.
 */
@Service
public class ChatOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(ChatOrchestrator.class);
    static final String REUSED_ID_ANSWER = "This request id was already used in this session for a different question. "
            + "Send the new question with a new request id.";
    static final String MODEL_ERROR_ANSWER = "Sorry, the language model is not available right now. "
            + "Please ask again later.";

    private final ChatClient chatClient;
    private final RetrievalService retrieval;
    private final McpToolDefinitions toolDefinitions;
    private final ResponsePublisher publisher;
    private final JsonMapper jsonMapper;
    private final Duration timeout;
    private final MeterRegistry meters;
    private final int partialChunkChars;
    private final ProcessedRequests processed;
    private final ObservationRegistry observations;

    public ChatOrchestrator(ChatClient chatClient, RetrievalService retrieval, McpToolDefinitions toolDefinitions,
                            ResponsePublisher publisher, JsonMapper jsonMapper, MeterRegistry meters,
                            ProcessedRequests processed, ObservationRegistry observations,
                            @Value("${app.chat.timeout:5m}") Duration timeout,
                            @Value("${app.chat.partial-chunk-chars:64}") int partialChunkChars) {
        this.meters = meters;
        this.observations = observations;
        this.processed = processed;
        this.partialChunkChars = partialChunkChars;
        this.chatClient = chatClient;
        this.retrieval = retrieval;
        this.toolDefinitions = toolDefinitions;
        this.publisher = publisher;
        this.jsonMapper = jsonMapper;
        this.timeout = timeout;
    }

    @KafkaListener(topics = AI_REQUESTS, groupId = "ai-service")
    public void onRequest(ChatRequest request) {
        log.info("Chat request {} (session {})", request.requestId(), request.sessionId());
        handle(request);
    }

    /**
     * A request is marked as processed only after its final answer or tool call was acknowledged by Kafka, so a
     * client retry with the same session and requestId (or a redelivery) neither streams the answer again nor proposes
     * the tool call twice. A failure to publish leaves it eligible for retry. A model failure is answered with an
     * apology, which is the final answer of the request like any other: the gateway forwards one final answer per
     * request, so a second answer produced by a retry would never reach the user. A processed requestId sent again
     * with a different question gets an explicit rejection instead of being ignored. The rejection is not a final
     * answer: the answer of the question first accepted under that id (e.g. a tool result still on its way) must still
     * reach the client.
     */
    void handle(ChatRequest request) {
        String key = key(request);
        String fingerprint = RequestKeys.fingerprint(request.query());
        Optional<String> previous = processed.fingerprint(key);
        if (previous.isPresent()) {
            if (previous.get().equals(fingerprint)) {
                log.info("Ignoring duplicate chat request {}", request.requestId());
                return;
            }
            log.warn("Request id {} was already used in session {} for a different question; rejected",
                    request.requestId(), request.sessionId());
            publisher.reject(request.requestId(), request.userId(), request.sessionId(), REUSED_ID_ANSWER);
            count("rejected_reused_id");
            return;
        }
        RetrievedContext context = retrieval.retrieve(request.query());
        List<ToolCallback> tools = toolDefinitions.definitions();

        StringBuilder answer = new StringBuilder();
        StringBuilder pending = new StringBuilder();
        List<AssistantMessage.ToolCall> toolCalls = new ArrayList<>();
        // The model streams on a Reactor thread, where the Kafka listener's observation is not current. Restoring it
        // around each chunk keeps the partial answers published from there in the request's trace.
        Observation listener = observations.getCurrentObservation();
        try {
            chatClient.prompt()
                    .system(PromptTemplates.ANSWER_SYSTEM.formatted(context.asPromptContext()))
                    .user(request.query())
                    // The model only proposes tool calls: spring.ai.chat.client.tool-calling.enabled=false keeps
                    // ChatClient from executing them, and tool-service runs them after the policy checks.
                    .toolCallbacks(tools)
                    .stream()
                    .chatResponse()
                    .doOnNext(chunk -> inScope(listener, () -> collect(request, chunk, answer, pending, toolCalls)))
                    .blockLast(timeout);
            flush(request, pending);
        } catch (RuntimeException e) {
            log.error("Model call failed for request {}", request.requestId(), e);
            publisher.answer(request.requestId(), request.userId(), request.sessionId(),
                    MODEL_ERROR_ANSWER, List.of(), context.sourceIds());
            processed.markDone(key, fingerprint);
            count("model_error");
            return;
        }

        if (toolCalls.isEmpty()) {
            publisher.answer(request.requestId(), request.userId(), request.sessionId(), answer.toString().trim(),
                    List.of(), context.sourceIds());
            processed.markDone(key, fingerprint);
            count("answered");
            return;
        }
        if (toolCalls.size() > 1) {
            log.warn("Model proposed {} tool calls for request {}; only the first is executed",
                    toolCalls.size(), request.requestId());
        }
        AssistantMessage.ToolCall call = toolCalls.getFirst();
        publisher.toolCall(new ToolCallEvent(request.requestId(), request.userId(), request.sessionId(),
                request.query(), call.name(), parseArguments(call.arguments()), context.sourceIds(), Instant.now()));
        processed.markDone(key, fingerprint);
        count("tool_call");
        log.info("Request {} -> tool call {}", request.requestId(), call.name());
    }

    /** {@code request:<sessionId>/<requestId>}; the question fingerprint is stored with it. */
    static String key(ChatRequest request) {
        return "request:" + RequestKeys.scope(request.sessionId(), request.requestId());
    }

    private static void inScope(Observation observation, Runnable action) {
        if (observation == null) {
            action.run();
        } else {
            observation.scoped(action);
        }
    }

    private void count(String outcome) {
        meters.counter("ai.chat.requests", "outcome", outcome).increment();
    }

    /**
     * Accumulates the streamed text. Deltas are coalesced into chunks of about {@code partialChunkChars} so a
     * streamed answer produces tens of Kafka records instead of one per token.
     */
    private void collect(ChatRequest request, ChatResponse chunk, StringBuilder answer, StringBuilder pending,
                         List<AssistantMessage.ToolCall> toolCalls) {
        if (chunk == null || chunk.getResult() == null) {
            return;
        }
        AssistantMessage output = chunk.getResult().getOutput();
        String delta = output.getText();
        if (delta != null && !delta.isEmpty()) {
            answer.append(delta);
            pending.append(delta);
            if (pending.length() >= partialChunkChars || delta.indexOf('\n') >= 0) {
                flush(request, pending);
            }
        }
        if (output.hasToolCalls()) {
            toolCalls.addAll(output.getToolCalls());
        }
    }

    private void flush(ChatRequest request, StringBuilder pending) {
        if (!pending.isEmpty()) {
            publisher.partial(request.requestId(), request.userId(), request.sessionId(), pending.toString());
            pending.setLength(0);
        }
    }

    private Map<String, Object> parseArguments(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return jsonMapper.readValue(json, new TypeReference<>() {});
        } catch (JacksonException e) {
            log.warn("Model returned non-JSON tool arguments: {}", json);
            return Map.of();
        }
    }
}
