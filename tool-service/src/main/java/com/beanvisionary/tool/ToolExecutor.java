package com.beanvisionary.tool;

import com.beanvisionary.common.ToolCallEvent;
import com.beanvisionary.common.ToolResultEvent;
import com.beanvisionary.common.ToolResultEvent.Status;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Executes a {@link ToolCallEvent}: idempotency check, discovery check, policy check (allowlist and schema), MCP
 * call, audit record.
 */
@Service
public class ToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(ToolExecutor.class);

    private final McpToolGateway gateway;
    private final ToolPolicy policy;
    private final ToolAuditLog audit;
    private final ExecutionLedger ledger;
    private final JsonMapper jsonMapper;

    public ToolExecutor(McpToolGateway gateway, ToolPolicy policy, ToolAuditLog audit, ExecutionLedger ledger,
                        JsonMapper jsonMapper) {
        this.gateway = gateway;
        this.policy = policy;
        this.audit = audit;
        this.ledger = ledger;
        this.jsonMapper = jsonMapper;
    }

    public ToolResultEvent execute(ToolCallEvent call) {
        Optional<ToolResultEvent> previous = ledger.find(call);
        if (previous.isPresent()) {
            log.info("Tool {} already executed for request {}; replaying its result", call.tool(), call.requestId());
            return audited(call, ToolPolicy.DUPLICATE, previous.get());
        }
        Optional<McpToolGateway.DiscoveredTool> tool;
        try {
            tool = gateway.find(call.tool());
        } catch (McpUnavailableException e) {
            // Not executed and not a policy rejection: report the outage as such.
            return audited(call, ToolPolicy.TOOL_SERVER_UNAVAILABLE,
                    ToolResultEvent.of(call, Status.ERROR, null, "the tool server is unavailable", 0));
        }
        if (tool.isEmpty()) {
            return audited(call, ToolPolicy.UNKNOWN_TOOL, ToolResultEvent.of(call, Status.REJECTED, null,
                    "tool '" + call.tool() + "' is not published by any MCP server", 0));
        }
        // A null argument is treated as omitted (models send nulls for optional arguments).
        Map<String, Object> args = withoutNulls(call.args());
        ToolPolicy.Decision decision = policy.evaluate(tool.get().tool(), args);
        if (!decision.isAllowed()) {
            return audited(call, decision.code(), ToolResultEvent.of(call, Status.REJECTED, null, decision.reason(), 0));
        }
        long start = System.nanoTime();
        ToolResultEvent result;
        try {
            McpSchema.CallToolResult response = gateway.call(tool.get(), args);
            long latencyMs = (System.nanoTime() - start) / 1_000_000;
            result = Boolean.TRUE.equals(response.isError())
                    ? ToolResultEvent.of(call, Status.ERROR, null, text(response), latencyMs)
                    : ToolResultEvent.of(call, Status.SUCCESS, structured(response), null, latencyMs);
        } catch (RuntimeException e) {
            long latencyMs = (System.nanoTime() - start) / 1_000_000;
            log.warn("MCP call {} failed for request {}", call.tool(), call.requestId(), e);
            result = ToolResultEvent.of(call, Status.ERROR, null,
                    "the tool server could not be reached (" + e.getClass().getSimpleName() + ")", latencyMs);
        }
        // Recorded even when the call failed: a timed-out call may have run on the server.
        ledger.record(call, result);
        return audited(call, ToolPolicy.ALLOWED, result);
    }

    private static Map<String, Object> withoutNulls(Map<String, Object> args) {
        Map<String, Object> clean = new LinkedHashMap<>();
        args.forEach((k, v) -> {
            if (v != null) {
                clean.put(k, v);
            }
        });
        return clean;
    }

    private ToolResultEvent audited(ToolCallEvent call, String decision, ToolResultEvent result) {
        audit.record(call, decision, result);
        return result;
    }

    private Map<String, Object> structured(McpSchema.CallToolResult result) {
        if (result.structuredContent() instanceof Map<?, ?> map) {
            return jsonMapper.convertValue(map, new TypeReference<>() {});
        }
        String text = text(result);
        try {
            return jsonMapper.readValue(text, new TypeReference<>() {});
        } catch (JacksonException notJsonObject) {
            return Map.of("text", text);
        }
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .distinct()
                .collect(Collectors.joining("\n"));
    }
}
