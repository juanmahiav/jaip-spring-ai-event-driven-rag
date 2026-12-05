package com.beanvisionary.ai.tools;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class McpToolDefinitionsTest {

    private static final List<String> ALLOWED = List.of("lookupOrder", "checkSanctionsList", "launchCampaign");

    @Test
    void aServerThatFailsOnlyHidesItsOwnTools() {
        McpSyncClient healthy = server(page(null, "a", "lookupOrder"));
        McpSyncClient down = mock(McpSyncClient.class);
        when(down.initialize()).thenThrow(new IllegalStateException("connection refused"));

        McpToolDefinitions definitions = new McpToolDefinitions(List.of(down, healthy), ALLOWED, 3);

        assertThat(names(definitions.definitions())).containsExactly("lookupOrder");
    }

    @Test
    void noServerAnsweringMeansNoTools() {
        McpSyncClient down = mock(McpSyncClient.class);
        when(down.listTools(any())).thenThrow(new IllegalStateException("timeout"));

        assertThat(new McpToolDefinitions(List.of(down), ALLOWED, 3).definitions()).isEmpty();
    }

    @Test
    void onlyAllowlistedToolsAreOfferedAndTheFirstServerWinsANameClash() {
        McpSyncClient first = server(page(null, "first", "lookupOrder", "deleteEverything"));
        McpSyncClient second = server(page(null, "second", "lookupOrder", "checkSanctionsList"));

        List<ToolCallback> offered = new McpToolDefinitions(List.of(first, second), ALLOWED, 3).definitions();

        assertThat(names(offered)).containsExactly("lookupOrder", "checkSanctionsList");
        assertThat(offered.getFirst().getToolDefinition().description()).isEqualTo("lookupOrder from first");
    }

    @Test
    void everyPageOfTheCatalogIsRead() {
        McpSyncClient client = server(page("p2", "a", "lookupOrder"));
        when(client.listTools(eq("p2"))).thenReturn(page(null, "a", "checkSanctionsList"));

        assertThat(names(new McpToolDefinitions(List.of(client), ALLOWED, 3).definitions()))
                .containsExactly("lookupOrder", "checkSanctionsList");
    }

    @Test
    void aServerThatKeepsReturningACursorIsReadUpToThePageLimit() {
        McpSyncClient client = server(page("again", "a", "lookupOrder"));
        when(client.listTools(eq("again"))).thenReturn(page("again", "a", "checkSanctionsList"));

        assertThat(names(new McpToolDefinitions(List.of(client), ALLOWED, 3).definitions()))
                .containsExactly("lookupOrder", "checkSanctionsList");
        verify(client, times(3)).listTools(any());
    }

    @Test
    void anOfferedToolCannotBeExecutedHere() {
        McpSyncClient client = server(page(null, "a", "lookupOrder"));

        ToolCallback tool = new McpToolDefinitions(List.of(client), ALLOWED, 3).definitions().getFirst();

        assertThat(tool.getToolDefinition().inputSchema()).contains("orderId");
        assertThatThrownBy(() -> tool.call("{}")).isInstanceOf(IllegalStateException.class);
        verify(client, never()).callTool(any());
    }

    /** A server that is not initialised yet and answers the first tools/list page with {@code first}. */
    private static McpSyncClient server(McpSchema.ListToolsResult first) {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.listTools(isNull())).thenReturn(first);
        return client;
    }

    private static McpSchema.ListToolsResult page(String nextCursor, String server, String... names) {
        List<McpSchema.Tool> tools = Arrays.stream(names)
                .map(n -> McpSchema.Tool.builder().name(n).description(n + " from " + server)
                        .inputSchema(Map.of("type", "object", "properties", Map.of("orderId", Map.of("type", "string"))))
                        .build())
                .toList();
        return new McpSchema.ListToolsResult(tools, nextCursor);
    }

    private static List<String> names(List<ToolCallback> callbacks) {
        return callbacks.stream().map(c -> c.getToolDefinition().name()).toList();
    }
}
