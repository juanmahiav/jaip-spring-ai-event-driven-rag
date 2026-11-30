package com.beanvisionary.common;

import java.util.Map;

/**
 * Tool invocation reported back to the client inside a {@link ChatResponse}.
 *
 * @param name tool name
 * @param args arguments used for the call
 */
public record ToolCall(String name, Map<String, Object> args) {
    public ToolCall {
        args = args == null ? Map.of() : args;
    }
}
