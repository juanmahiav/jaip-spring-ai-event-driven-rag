package com.beanvisionary.ai.support;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;

/**
 * Test double for the LLM: returns scripted responses and records the prompts it received.
 */
public class ScriptedChatModel implements ChatModel {

    private final ConcurrentLinkedQueue<Supplier<Flux<ChatResponse>>> streams = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<String> calls = new ConcurrentLinkedQueue<>();
    private final List<Prompt> prompts = Collections.synchronizedList(new ArrayList<>());

    /** Next streamed answer: plain text chunks. */
    public void streamText(String... chunks) {
        streams.add(() -> Flux.fromArray(chunks).map(c -> response(new AssistantMessage(c))));
    }

    /** Next streamed answer: the model asks for a tool. */
    public void streamToolCall(String tool, String argumentsJson) {
        AssistantMessage message = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("call-1", "function", tool, argumentsJson)))
                .build();
        streams.add(() -> Flux.just(response(message)));
    }

    /** Next streamed answer: the model is unavailable. */
    public void streamError() {
        streams.add(() -> Flux.error(new IllegalStateException("connection refused")));
    }

    /** Next non-streamed answer (second pass after a tool). */
    public void callText(String text) {
        calls.add(text);
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        prompts.add(prompt);
        String text = calls.poll();
        if (text == null) {
            throw new IllegalStateException("no scripted call response");
        }
        return response(new AssistantMessage(text));
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        prompts.add(prompt);
        Supplier<Flux<ChatResponse>> next = streams.poll();
        // Like a real model client, the stream emits on another thread than the caller's.
        return next == null ? Flux.error(new IllegalStateException("no scripted stream response"))
                : next.get().publishOn(Schedulers.boundedElastic());
    }

    /** ChatClient attaches tool definitions only when the model's options support tool calling. */
    @Override
    public ToolCallingChatOptions getOptions() {
        return ToolCallingChatOptions.builder().build();
    }

    public List<Prompt> prompts() {
        return List.copyOf(prompts);
    }

    public void reset() {
        streams.clear();
        calls.clear();
        prompts.clear();
    }

    private static ChatResponse response(AssistantMessage message) {
        return new ChatResponse(List.of(new Generation(message)));
    }
}
