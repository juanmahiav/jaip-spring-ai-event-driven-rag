package com.beanvisionary.tool;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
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
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single entry point from tool-service to the MCP server(s).
 * <p>
 * Tools are discovered with {@code tools/list}. Each server's answer is cached on its own for
 * {@code app.mcp.catalog-ttl}, so one server being down does not hide the tools of the others. Clients are
 * initialised lazily, so tool-service starts even when the MCP server is not up yet. At most
 * {@code app.mcp.max-tool-pages} pages are read per server, so a server that keeps returning a cursor cannot hold the
 * Kafka listener beyond its poll budget; tools on later pages are ignored (and logged).
 */
@Component
public class McpToolGateway {

    private static final Logger log = LoggerFactory.getLogger(McpToolGateway.class);
    /** Request {@code _meta} entry with the idempotency key; side-effecting tools such as launchCampaign honour it. */
    static final String IDEMPOTENCY_KEY_META = "com.beanvisionary/idempotency-key";

    private final List<McpSyncClient> clients;
    private final Duration catalogTtl;
    private final int maxToolPages;
    private final Clock clock;
    private final ObservationRegistry observations;

    /** Last successful {@code tools/list} of each server; a failed refresh keeps the previous one. */
    private final Map<McpSyncClient, ServerCatalog> servers = new ConcurrentHashMap<>();

    public McpToolGateway(List<McpSyncClient> clients,
                          @Value("${app.mcp.catalog-ttl:60s}") Duration catalogTtl,
                          @Value("${app.mcp.max-tool-pages:3}") int maxToolPages,
                          Clock clock,
                          ObservationRegistry observations) {
        if (maxToolPages < 1) {
            throw new IllegalArgumentException("app.mcp.max-tool-pages must be at least 1");
        }
        this.clients = clients;
        this.catalogTtl = catalogTtl;
        this.maxToolPages = maxToolPages;
        this.clock = clock;
        this.observations = observations;
    }

    /** A tool published by one of the MCP servers. */
    public record DiscoveredTool(McpSchema.Tool tool, McpSyncClient client) {
    }

    private record ServerCatalog(Map<String, McpSchema.Tool> tools, Instant refreshedAt) {
    }

    /**
     * Finds a tool. A tool listed by a server whose catalog is fresh is returned without a network call; otherwise
     * every server is asked again (a server may have added the tool).
     *
     * @return the tool, or empty if every MCP server answered {@code tools/list} and none publishes it
     * @throws McpUnavailableException if no server publishes the tool but at least one server could not be asked, so
     *                                 its absence is not proven
     */
    public Optional<DiscoveredTool> find(String name) {
        DiscoveredTool known = merged(true).get(name);
        if (known != null) {
            return Optional.of(known);
        }
        boolean complete = refresh();
        DiscoveredTool tool = merged(false).get(name);
        if (tool != null) {
            return Optional.of(tool);
        }
        if (!complete) {
            throw new McpUnavailableException("tools/list failed; the tool server is unavailable");
        }
        return Optional.empty();
    }

    /**
     * Calls the tool inside an {@code mcp.tool.call} observation: one span per call (child of the Kafka listener
     * span, propagated to the MCP server) and a timer tagged with the tool name and outcome.
     *
     * @param idempotencyKey sent in the request {@code _meta}, so the server can run a side effect at most once per
     *                       key even if tool-service lost its ledger (restart)
     */
    public McpSchema.CallToolResult call(DiscoveredTool tool, Map<String, Object> args, String idempotencyKey) {
        Observation observation = Observation.createNotStarted("mcp.tool.call", observations)
                .contextualName("mcp tools/call " + tool.tool().name())
                .lowCardinalityKeyValue("tool", tool.tool().name())
                .lowCardinalityKeyValue("outcome", "exception");
        return observation.observe(() -> {
            McpSchema.CallToolResult result = tool.client().callTool(new McpSchema.CallToolRequest(tool.tool().name(),
                    args, Map.of(IDEMPOTENCY_KEY_META, idempotencyKey)));
            observation.lowCardinalityKeyValue("outcome", Boolean.TRUE.equals(result.isError()) ? "tool_error" : "success");
            return result;
        });
    }

    /**
     * Lists the tools of every MCP server and updates each server's catalog that answered.
     *
     * @return true if every server answered {@code tools/list}
     */
    public synchronized boolean refresh() {
        boolean complete = true;
        for (McpSyncClient client : clients) {
            complete &= refresh(client);
        }
        return complete;
    }

    private boolean refresh(McpSyncClient client) {
        try {
            if (!client.isInitialized()) {
                client.initialize();
            }
            Map<String, McpSchema.Tool> tools = new LinkedHashMap<>();
            String cursor = null;
            int pages = 0;
            do {
                McpSchema.ListToolsResult page = client.listTools(cursor);
                page.tools().forEach(t -> tools.putIfAbsent(t.name(), t));
                cursor = page.nextCursor();
            } while (cursor != null && ++pages < maxToolPages);
            if (cursor != null) {
                log.warn("MCP server {} publishes more than {} page(s) of tools (app.mcp.max-tool-pages); the tools on "
                        + "later pages are ignored", client.getClientInfo(), maxToolPages);
            }
            servers.put(client, new ServerCatalog(Map.copyOf(tools), clock.instant()));
            log.info("MCP catalog of {} refreshed: {}", client.getClientInfo(), tools.keySet());
            return true;
        } catch (RuntimeException e) {
            log.warn("MCP tools/list failed for {}: {}", client.getClientInfo(), e.toString());
            return false;
        }
    }

    /** Tools of all servers, in client order (the first server publishing a name wins). */
    private Map<String, DiscoveredTool> merged(boolean freshOnly) {
        Instant now = clock.instant();
        Map<String, DiscoveredTool> merged = new LinkedHashMap<>();
        for (McpSyncClient client : clients) {
            ServerCatalog catalog = servers.get(client);
            if (catalog == null || freshOnly && Duration.between(catalog.refreshedAt(), now).compareTo(catalogTtl) > 0) {
                continue;
            }
            catalog.tools().forEach((name, tool) -> merged.putIfAbsent(name, new DiscoveredTool(tool, client)));
        }
        return merged;
    }
}
