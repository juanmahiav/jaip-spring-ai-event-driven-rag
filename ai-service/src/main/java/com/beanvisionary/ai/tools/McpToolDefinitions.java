package com.beanvisionary.ai.tools;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.McpToolUtils;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Builds the tool list offered to the model from what the MCP servers publish ({@code tools/list}).
 * <p>
 * Every server is initialised and asked on its own, on each request: a server that is down or fails only hides its
 * own tools, and the model is offered those of the servers that answered. Least privilege at prompt level: only tools
 * in {@code app.tools.allowed} are offered; tool-service checks the same allowlist again before executing, so a
 * hallucinated name is rejected and audited. If two servers publish the same name, the first configured one wins, as
 * in tool-service. The MCP clients are used for discovery only; the returned callbacks cannot execute tools.
 */
@Component
public class McpToolDefinitions {

    private static final Logger log = LoggerFactory.getLogger(McpToolDefinitions.class);

    private final List<McpSyncClient> clients;
    private final Set<String> allowed;

    public McpToolDefinitions(List<McpSyncClient> clients, @Value("${app.tools.allowed}") List<String> allowed) {
        this.clients = clients;
        // Blank entries are ignored, so an empty allowlist offers no tools to the model.
        this.allowed = allowed.stream().map(String::trim).filter(n -> !n.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    /** Definitions of the allowlisted tools of every MCP server that answered; empty if none did. */
    public List<ToolCallback> definitions() {
        Map<String, ToolCallback> offered = new LinkedHashMap<>();
        for (McpSyncClient client : clients) {
            List<McpSchema.Tool> tools;
            try {
                tools = listTools(client);
            } catch (RuntimeException e) {
                log.warn("MCP tool discovery failed for {}, its tools are not offered: {}", client.getClientInfo(),
                        e.toString());
                continue;
            }
            for (McpSchema.Tool tool : tools) {
                if (!allowed.contains(tool.name())) {
                    log.debug("MCP tool '{}' hidden from the model: not in app.tools.allowed", tool.name());
                } else if (!offered.containsKey(tool.name())) {
                    offered.put(tool.name(),
                            new DefinitionOnlyToolCallback(McpToolUtils.createToolDefinition(tool.name(), tool)));
                }
            }
        }
        return List.copyOf(offered.values());
    }

    private static List<McpSchema.Tool> listTools(McpSyncClient client) {
        if (!client.isInitialized()) {
            client.initialize();
        }
        List<McpSchema.Tool> tools = new ArrayList<>();
        String cursor = null;
        do {
            McpSchema.ListToolsResult page = client.listTools(cursor);
            tools.addAll(page.tools());
            cursor = page.nextCursor();
        } while (cursor != null);
        return tools;
    }
}
