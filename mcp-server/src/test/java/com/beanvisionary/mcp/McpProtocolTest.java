package com.beanvisionary.mcp;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Talks to the running server with the MCP Java SDK client over streamable HTTP: initialize, tools/list and
 * tools/call, exactly like tool-service and ai-service do.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class McpProtocolTest {

    @LocalServerPort
    int port;

    McpSyncClient client;

    @BeforeEach
    void connect() {
        client = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp").build())
                .requestTimeout(Duration.ofSeconds(10))
                .build();
        client.initialize();
    }

    @AfterEach
    void close() {
        client.closeGracefully();
    }

    @Test
    void publishesTheThreeBusinessToolsWithSchemasAndAnnotations() {
        var tools = client.listTools().tools();

        assertThat(tools).extracting(McpSchema.Tool::name)
                .containsExactlyInAnyOrder("checkSanctionsList", "lookupOrder", "launchCampaign");
        McpSchema.Tool sanctions = tools.stream().filter(t -> t.name().equals("checkSanctionsList")).findFirst().orElseThrow();
        assertThat(sanctions.inputSchema()).containsEntry("required", java.util.List.of("name"));
        assertThat(sanctions.annotations().readOnlyHint()).isTrue();
        McpSchema.Tool campaign = tools.stream().filter(t -> t.name().equals("launchCampaign")).findFirst().orElseThrow();
        assertThat(campaign.annotations().readOnlyHint()).isFalse();
    }

    @Test
    void callsAToolAndReturnsJson() {
        McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("lookupOrder", Map.of("orderId", "B7788")));

        assertThat(result.isError()).isFalse();
        assertThat(((McpSchema.TextContent) result.content().getFirst()).text())
                .contains("\"found\":true").contains("\"status\":\"PENDING\"");
    }

    @Test
    void domainValidationErrorsAreReturnedAsToolErrors() {
        McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("launchCampaign", Map.of("budget", 1_000_000)));

        assertThat(result.isError()).isTrue();
        assertThat(((McpSchema.TextContent) result.content().getFirst()).text()).contains("maximum");
    }
}
