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
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.campaigns.store=${java.io.tmpdir}/mcp-protocol-test-${random.uuid}/campaigns.json")
class McpProtocolTest {

    @LocalServerPort
    int port;

    McpSyncClient client;

    @BeforeEach
    void connect() {
        client = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp").build())
                .requestTimeout(Duration.ofSeconds(30))   // the first call after startup can be slow on a busy machine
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
        // The idempotency key travels in _meta, not as a tool argument.
        assertThat(((Map<?, ?>) campaign.inputSchema().get("properties")).keySet()).map(String::valueOf)
                .containsExactlyInAnyOrder("budget", "channel", "audienceId", "creative");
    }

    @Test
    void callsAToolAndReturnsJson() {
        McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("lookupOrder", Map.of("orderId", "B7788")));

        assertThat(result.isError()).isFalse();
        assertThat(((McpSchema.TextContent) result.content().getFirst()).text())
                .contains("\"found\":true").contains("\"status\":\"PENDING\"");
    }

    @Test
    void launchCampaignHonoursTheIdempotencyKeyInMeta() {
        Map<String, Object> meta = Map.of("com.beanvisionary/idempotency-key", "s1/r1/launchCampaign");
        McpSchema.CallToolResult first = client.callTool(new McpSchema.CallToolRequest("launchCampaign", Map.of("budget", 500), meta));
        McpSchema.CallToolResult again = client.callTool(new McpSchema.CallToolRequest("launchCampaign", Map.of("budget", 500), meta));

        String firstText = ((McpSchema.TextContent) first.content().getFirst()).text();
        String againText = ((McpSchema.TextContent) again.content().getFirst()).text();
        String campaignId = firstText.replaceAll(".*\"campaignId\":\"(cmp_[A-Z0-9]+)\".*", "$1");
        assertThat(firstText).contains("\"replayed\":false");
        assertThat(againText).contains("\"campaignId\":\"" + campaignId + "\"").contains("\"replayed\":true");
    }

    @Test
    void aKeyRepeatedWithOtherArgumentsIsAToolError() {
        Map<String, Object> meta = Map.of("com.beanvisionary/idempotency-key", "s1/r2/launchCampaign");
        client.callTool(new McpSchema.CallToolRequest("launchCampaign", Map.of("budget", 500), meta));
        McpSchema.CallToolResult other = client.callTool(
                new McpSchema.CallToolRequest("launchCampaign", Map.of("budget", 900), meta));

        assertThat(other.isError()).isTrue();
        assertThat(((McpSchema.TextContent) other.content().getFirst()).text()).contains("new key");
    }

    @Test
    void domainValidationErrorsAreReturnedAsToolErrors() {
        McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("launchCampaign", Map.of("budget", 1_000_000)));

        assertThat(result.isError()).isTrue();
        assertThat(((McpSchema.TextContent) result.content().getFirst()).text()).contains("maximum");
    }
}
