package com.beanvisionary.ai.tools;

import io.modelcontextprotocol.client.McpSyncClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * Builds the tool list offered to the model from what the MCP server publishes ({@code tools/list}).
 * <p>
 * The MCP client is used for discovery only; the returned callbacks cannot execute tools. The Spring AI provider
 * caches the list and invalidates it when the server sends {@code notifications/tools/list_changed}.
 */
@Component
public class McpToolDefinitions {

    private static final Logger log = LoggerFactory.getLogger(McpToolDefinitions.class);

    private final List<McpSyncClient> clients;
    private final SyncMcpToolCallbackProvider provider;

    public McpToolDefinitions(List<McpSyncClient> clients, SyncMcpToolCallbackProvider provider) {
        this.clients = clients;
        this.provider = provider;
    }

    /** Tool definitions for the next prompt, or an empty list if the MCP server is unavailable. */
    public List<ToolCallback> definitions() {
        try {
            boolean initialisedNow = false;
            for (McpSyncClient client : clients) {
                if (!client.isInitialized()) {
                    client.initialize();
                    initialisedNow = true;
                }
            }
            if (initialisedNow) {
                provider.invalidateCache();
            }
            return Arrays.stream(provider.getToolCallbacks())
                    .<ToolCallback>map(DefinitionOnlyToolCallback::new)
                    .toList();
        } catch (RuntimeException e) {
            log.warn("MCP tool discovery failed, answering without tools: {}", e.toString());
            return List.of();
        }
    }
}
