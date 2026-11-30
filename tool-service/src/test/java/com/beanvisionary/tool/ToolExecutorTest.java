package com.beanvisionary.tool;

import com.beanvisionary.common.ToolCallEvent;
import com.beanvisionary.common.ToolResultEvent;
import com.beanvisionary.common.ToolResultEvent.Status;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ToolExecutorTest {

    private final McpToolGateway gateway = mock(McpToolGateway.class);
    private final ToolExecutor executor = new ToolExecutor(gateway, JsonMapper.builder().build());
    private final McpToolGateway.DiscoveredTool lookupOrder = new McpToolGateway.DiscoveredTool(
            McpSchema.Tool.builder().name("lookupOrder").inputSchema(Map.of("type", "object")).build(),
            mock(McpSyncClient.class));

    private static ToolCallEvent call(String tool, Map<String, Object> args) {
        return new ToolCallEvent("r-1", "u-1", "s-1", "where is my order?", tool, args, List.of("doc:1"), Instant.now());
    }

    @Test
    void unknownToolsAreRejectedWithoutCallingTheServer() {
        when(gateway.find("deleteEverything")).thenReturn(Optional.empty());

        ToolResultEvent result = executor.execute(call("deleteEverything", Map.of()));

        assertThat(result.status()).isEqualTo(Status.REJECTED);
        assertThat(result.error()).contains("not published");
        assertThat(result.sessionId()).isEqualTo("s-1");
        assertThat(result.sources()).containsExactly("doc:1");
    }

    @Test
    void successfulCallsParseTheJsonTextContent() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(lookupOrder));
        when(gateway.call(any(), anyMap())).thenReturn(McpSchema.CallToolResult.builder()
                .addTextContent("{\"orderId\":\"A1234\",\"found\":true}").isError(false).build());

        ToolResultEvent result = executor.execute(call("lookupOrder", Map.of("orderId", "A1234")));

        assertThat(result.status()).isEqualTo(Status.SUCCESS);
        assertThat(result.result()).containsEntry("orderId", "A1234").containsEntry("found", true);
        assertThat(result.latencyMs()).isGreaterThanOrEqualTo(0);
    }

    @Test
    void toolErrorsAreReportedAsErrors() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(lookupOrder));
        when(gateway.call(any(), anyMap())).thenReturn(McpSchema.CallToolResult.builder()
                .addTextContent("orderId must be one letter followed by 4-10 digits").isError(true).build());

        ToolResultEvent result = executor.execute(call("lookupOrder", Map.of("orderId", "x")));

        assertThat(result.status()).isEqualTo(Status.ERROR);
        assertThat(result.error()).contains("orderId must be");
        assertThat(result.result()).isEmpty();
    }

    @Test
    void transportFailuresDoNotLeakExceptionMessages() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(lookupOrder));
        when(gateway.call(any(), anyMap())).thenThrow(new IllegalStateException("connection refused to 10.0.0.12:8091"));

        ToolResultEvent result = executor.execute(call("lookupOrder", Map.of("orderId", "A1234")));

        assertThat(result.status()).isEqualTo(Status.ERROR);
        assertThat(result.error()).contains("IllegalStateException").doesNotContain("10.0.0.12");
    }
}
