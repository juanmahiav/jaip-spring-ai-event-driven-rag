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

/**
 * Single entry point from tool-service to the MCP server(s).
 * <p>
 * Tools are discovered with {@code tools/list} and cached for {@code app.mcp.catalog-ttl}. Clients are initialised
 * lazily, so tool-service starts even when the MCP server is not up yet.
 */
@Component
public class McpToolGateway {

    private static final Logger log = LoggerFactory.getLogger(McpToolGateway.class);
    /** Request {@code _meta} entry with the idempotency key; side-effecting tools such as launchCampaign honour it. */
    static final String IDEMPOTENCY_KEY_META = "com.beanvisionary/idempotency-key";

    private final List<McpSyncClient> clients;
    private final Duration catalogTtl;
    private final Clock clock;
    private final ObservationRegistry observations;

    private volatile Map<String, DiscoveredTool> catalog = Map.of();
    private volatile Instant refreshedAt = Instant.EPOCH;

    public McpToolGateway(List<McpSyncClient> clients,
                          @Value("${app.mcp.catalog-ttl:60s}") Duration catalogTtl,
                          Clock clock,
                          ObservationRegistry observations) {
        this.clients = clients;
        this.catalogTtl = catalogTtl;
        this.clock = clock;
        this.observations = observations;
    }

    /** A tool published by one of the MCP servers. */
    public record DiscoveredTool(McpSchema.Tool tool, McpSyncClient client) {
    }

    /** Current catalog keyed by tool name, refreshed when stale (a failed refresh keeps the previous catalog). */
    public Map<String, DiscoveredTool> catalog() {
        if (Duration.between(refreshedAt, clock.instant()).compareTo(catalogTtl) > 0) {
            refresh();
        }
        return catalog;
    }

    /**
     * Finds a tool, refreshing the catalog once if the name is unknown (the server may have added it).
     *
     * @return the tool, or empty if every MCP server answered {@code tools/list} and none publishes it
     * @throws McpUnavailableException if the tool is unknown and discovery failed, so its absence is not proven
     */
    public Optional<DiscoveredTool> find(String name) {
        DiscoveredTool tool = catalog().get(name);
        if (tool != null) {
            return Optional.of(tool);
        }
        if (!refresh()) {
            throw new McpUnavailableException("tools/list failed; the tool server is unavailable");
        }
        return Optional.ofNullable(catalog.get(name));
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
     * Lists the tools of every MCP server. The catalog is replaced only when all servers answered.
     *
     * @return true if every server answered {@code tools/list}
     */
    public synchronized boolean refresh() {
        Map<String, DiscoveredTool> fresh = new LinkedHashMap<>();
        boolean complete = true;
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
                complete = false;
                log.warn("MCP tools/list failed for {}: {}", client.getClientInfo(), e.toString());
            }
        }
        if (complete) {
            catalog = Map.copyOf(fresh);
            refreshedAt = clock.instant();
            log.info("MCP catalog refreshed: {}", catalog.keySet());
        }
        return complete;
    }
}
