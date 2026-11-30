package com.beanvisionary.ai.chat;

import com.beanvisionary.ai.rag.RetrievalService;
import com.beanvisionary.ai.rag.RetrievalService.RetrievedContext;
import com.beanvisionary.ai.tools.McpToolDefinitions;
import com.beanvisionary.common.ChatRequest;
import com.beanvisionary.common.ToolCallEvent;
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

import static com.beanvisionary.common.KafkaTopics.AI_REQUESTS;

/**
 * Handles a chat request: retrieves context (RAG), streams the model answer and, when the model asks for a tool,
 * publishes a {@link ToolCallEvent} instead of executing it.
 */
@Service
public class ChatOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(ChatOrchestrator.class);

    private final ChatClient chatClient;
    private final RetrievalService retrieval;
    private final McpToolDefinitions toolDefinitions;
    private final ResponsePublisher publisher;
    private final JsonMapper jsonMapper;
    private final Duration timeout;

    public ChatOrchestrator(ChatClient chatClient, RetrievalService retrieval, McpToolDefinitions toolDefinitions,
                            ResponsePublisher publisher, JsonMapper jsonMapper,
                            @Value("${app.chat.timeout:5m}") Duration timeout) {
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

    void handle(ChatRequest request) {
        RetrievedContext context = retrieval.retrieve(request.query());
        List<ToolCallback> tools = toolDefinitions.definitions();

        StringBuilder answer = new StringBuilder();
        List<AssistantMessage.ToolCall> toolCalls = new ArrayList<>();
        try {
            chatClient.prompt()
                    .system(Prompts.ANSWER_SYSTEM.formatted(context.asPromptContext()))
                    .user(request.query())
                    // The model only proposes tool calls: spring.ai.chat.client.tool-calling.enabled=false keeps
                    // ChatClient from executing them, and tool-service runs them after the policy checks.
                    .toolCallbacks(tools)
                    .stream()
                    .chatResponse()
                    .doOnNext(chunk -> collect(request, chunk, answer, toolCalls))
                    .blockLast(timeout);
        } catch (RuntimeException e) {
            log.error("Model call failed for request {}", request.requestId(), e);
            publisher.answer(request.requestId(), request.userId(), request.sessionId(),
                    "Sorry, the language model is not available right now. Please try again later.",
                    List.of(), context.sourceIds());
            return;
        }

        if (toolCalls.isEmpty()) {
            publisher.answer(request.requestId(), request.userId(), request.sessionId(), answer.toString().trim(),
                    List.of(), context.sourceIds());
            return;
        }
        if (toolCalls.size() > 1) {
            log.warn("Model proposed {} tool calls for request {}; only the first is executed",
                    toolCalls.size(), request.requestId());
        }
        AssistantMessage.ToolCall call = toolCalls.getFirst();
        publisher.toolCall(new ToolCallEvent(request.requestId(), request.userId(), request.sessionId(),
                request.query(), call.name(), parseArguments(call.arguments()), context.sourceIds(), Instant.now()));
        log.info("Request {} -> tool call {}", request.requestId(), call.name());
    }

    private void collect(ChatRequest request, ChatResponse chunk, StringBuilder answer,
                         List<AssistantMessage.ToolCall> toolCalls) {
        if (chunk == null || chunk.getResult() == null) {
            return;
        }
        AssistantMessage output = chunk.getResult().getOutput();
        String delta = output.getText();
        if (delta != null && !delta.isEmpty()) {
            answer.append(delta);
            publisher.partial(request.requestId(), request.userId(), request.sessionId(), delta);
        }
        if (output.hasToolCalls()) {
            toolCalls.addAll(output.getToolCalls());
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
