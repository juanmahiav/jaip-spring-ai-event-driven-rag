package com.beanvisionary.ai.tools;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * Exposes an MCP tool's definition (name, description, input schema) to the model without the ability to run it.
 * <p>
 * Tools are executed only by tool-service, after policy checks, through Kafka. Even if internal tool execution
 * were enabled by mistake, ai-service could not call the MCP server.
 */
public final class DefinitionOnlyToolCallback implements ToolCallback {

    private final ToolDefinition definition;

    public DefinitionOnlyToolCallback(ToolDefinition definition) {
        this.definition = definition;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return definition;
    }

    @Override
    public String call(String toolInput) {
        throw new IllegalStateException("Tool '" + definition.name() + "' is executed by tool-service, not ai-service");
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        return call(toolInput);
    }
}
