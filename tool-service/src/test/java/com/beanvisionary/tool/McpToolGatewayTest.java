package com.beanvisionary.tool;

import io.micrometer.observation.ObservationRegistry;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class McpToolGatewayTest {

    private final McpSyncClient client = mock(McpSyncClient.class);
    private final McpToolGateway gateway = new McpToolGateway(List.of(client), Duration.ofMinutes(1), Clock.systemUTC(),
            ObservationRegistry.NOOP);

    @Test
    void anUnknownToolIsReportedOnlyWhenTheServerAnswered() {
        when(client.isInitialized()).thenReturn(true);
        when(client.listTools(any())).thenReturn(new McpSchema.ListToolsResult(
                List.of(Schemas.tool("lookupOrder", Schemas.LOOKUP_ORDER)), null));

        assertThat(gateway.find("lookupOrder")).isPresent();
        assertThat(gateway.find("deleteEverything")).isEmpty();
    }

    @Test
    void callsCarryTheIdempotencyKeyInMeta() {
        McpToolGateway.DiscoveredTool campaign = new McpToolGateway.DiscoveredTool(
                Schemas.tool("launchCampaign", Schemas.LAUNCH_CAMPAIGN), client);
        when(client.callTool(any())).thenReturn(McpSchema.CallToolResult.builder().addTextContent("{}").isError(false).build());

        gateway.call(campaign, Map.of("budget", 100), "s-1/r-1/launchCampaign");

        ArgumentCaptor<McpSchema.CallToolRequest> request = ArgumentCaptor.forClass(McpSchema.CallToolRequest.class);
        verify(client).callTool(request.capture());
        assertThat(request.getValue().arguments()).containsEntry("budget", 100);
        assertThat(request.getValue().meta()).containsEntry("com.beanvisionary/idempotency-key", "s-1/r-1/launchCampaign");
    }

    @Test
    void aFailedDiscoveryIsAnOutageNotAnUnknownTool() {
        when(client.isInitialized()).thenReturn(true);
        when(client.listTools(any())).thenThrow(new IllegalStateException("connection refused"));

        assertThatThrownBy(() -> gateway.find("lookupOrder")).isInstanceOf(McpUnavailableException.class);
    }
}
