package com.beanvisionary.tool;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Single entry point from tool-service to the MCP server(s).
 * <p>
 * Tools are discovered with {@code tools/list} and cached for {@code app.mcp.catalog-ttl}. Clients are initialised
 * lazily, so tool-service starts even when the MCP server is not up yet.
 */
@Component
public class McpToolGateway {

    private static final Logger log = LoggerFactory.getLogger(McpToolGateway.class);

    private final List<McpSyncClient> clients;
    private final Duration catalogTtl;
    private final Clock clock;

    private volatile Map<String, DiscoveredTool> catalog = Map.of();
    private volatile Instant refreshedAt = Instant.EPOCH;

    public McpToolGateway(List<McpSyncClient> clients,
                          @Value("${app.mcp.catalog-ttl:60s}") Duration catalogTtl,
                          Clock clock) {
        this.clients = clients;
        this.catalogTtl = catalogTtl;
        this.clock = clock;
    }

    /** A tool published by one of the MCP servers. */
    public record DiscoveredTool(McpSchema.Tool tool, McpSyncClient client) {
    }

    /** Current catalog keyed by tool name, refreshed when stale. */
    public Map<String, DiscoveredTool> catalog() {
        if (Duration.between(refreshedAt, clock.instant()).compareTo(catalogTtl) > 0) {
            refresh();
        }
        return catalog;
    }

    /** Finds a tool, refreshing the catalog once if the name is unknown (the server may have added it). */
    public Optional<DiscoveredTool> find(String name) {
        DiscoveredTool tool = catalog().get(name);
        if (tool == null) {
            refresh();
            tool = catalog.get(name);
        }
        return Optional.ofNullable(tool);
    }

    public McpSchema.CallToolResult call(DiscoveredTool tool, Map<String, Object> args) {
        return tool.client().callTool(new McpSchema.CallToolRequest(tool.tool().name(), args));
    }

    public synchronized void refresh() {
        Map<String, DiscoveredTool> fresh = new LinkedHashMap<>();
        for (McpSyncClient client : clients) {
            try {
                if (!client.isInitialized()) {
                    client.initialize();
                }
                String cursor = null;
                do {
                    McpSchema.ListToolsResult page = client.listTools(cursor);
                    page.tools().forEach(t -> fresh.putIfAbsent(t.name(), new DiscoveredTool(t, client)));
                    cursor = page.nextCursor();
                } while (cursor != null);
            } catch (RuntimeException e) {
                log.warn("MCP tools/list failed for {}: {}", client.getClientInfo().name(), e.toString());
            }
        }
        if (!fresh.isEmpty() || catalog.isEmpty()) {
            catalog = Map.copyOf(fresh);
            refreshedAt = clock.instant();
            log.info("MCP catalog refreshed: {}", catalog.keySet());
        }
    }
}
