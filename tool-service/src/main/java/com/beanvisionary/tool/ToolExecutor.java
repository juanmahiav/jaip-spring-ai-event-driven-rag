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

import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** Executes a {@link ToolCallEvent} against the MCP server and turns the outcome into a {@link ToolResultEvent}. */
@Service
public class ToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(ToolExecutor.class);

    private final McpToolGateway gateway;
    private final JsonMapper jsonMapper;

    public ToolExecutor(McpToolGateway gateway, JsonMapper jsonMapper) {
        this.gateway = gateway;
        this.jsonMapper = jsonMapper;
    }

    public ToolResultEvent execute(ToolCallEvent call) {
        Optional<McpToolGateway.DiscoveredTool> tool = gateway.find(call.tool());
        if (tool.isEmpty()) {
            return ToolResultEvent.of(call, Status.REJECTED, null,
                    "Tool '" + call.tool() + "' is not published by any MCP server", 0);
        }
        long start = System.nanoTime();
        try {
            McpSchema.CallToolResult result = gateway.call(tool.get(), call.args());
            long latencyMs = (System.nanoTime() - start) / 1_000_000;
            if (Boolean.TRUE.equals(result.isError())) {
                return ToolResultEvent.of(call, Status.ERROR, null, text(result), latencyMs);
            }
            return ToolResultEvent.of(call, Status.SUCCESS, structured(result), null, latencyMs);
        } catch (RuntimeException e) {
            long latencyMs = (System.nanoTime() - start) / 1_000_000;
            log.warn("MCP call {} failed for request {}", call.tool(), call.requestId(), e);
            return ToolResultEvent.of(call, Status.ERROR, null,
                    "The tool server could not be reached (" + e.getClass().getSimpleName() + ")", latencyMs);
        }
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
