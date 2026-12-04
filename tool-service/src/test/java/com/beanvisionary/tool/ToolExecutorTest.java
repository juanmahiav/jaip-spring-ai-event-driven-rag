package com.beanvisionary.tool;

import com.beanvisionary.common.ToolCallEvent;
import com.beanvisionary.common.ToolResultEvent;
import com.beanvisionary.common.ToolResultEvent.Status;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ToolExecutorTest {

    private final McpToolGateway gateway = mock(McpToolGateway.class);
    private final ToolAuditLog audit = mock(ToolAuditLog.class);
    private final ToolPolicy policy = new ToolPolicy(List.of("lookupOrder", "launchCampaign"), Schemas.JSON);
    private final ExecutionLedger ledger = new ExecutionLedger(Duration.ofHours(1), Clock.systemUTC());
    private final ToolExecutor executor = new ToolExecutor(gateway, policy, audit, ledger, Schemas.JSON, 3,
            Duration.ZERO, List.of("launchCampaign"));
    private final McpToolGateway.DiscoveredTool lookupOrder = new McpToolGateway.DiscoveredTool(
            Schemas.tool("lookupOrder", Schemas.LOOKUP_ORDER, Schemas.READ_ONLY), mock(McpSyncClient.class));
    private final McpToolGateway.DiscoveredTool campaign = new McpToolGateway.DiscoveredTool(
            Schemas.tool("launchCampaign", Schemas.LAUNCH_CAMPAIGN, Schemas.SIDE_EFFECT), mock(McpSyncClient.class));

    private static McpSchema.CallToolResult ok(String json) {
        return McpSchema.CallToolResult.builder().addTextContent(json).isError(false).build();
    }

    private static ToolCallEvent call(String tool, Map<String, Object> args) {
        return new ToolCallEvent("r-1", "u-1", "s-1", "where is my order?", tool, args, List.of("doc:1"), Instant.now());
    }

    @Test
    void anAuditFailureAfterASuccessfulCallDoesNotRepeatTheCallOrReplaceItsResult() {
        for (McpToolGateway.DiscoveredTool tool : List.of(lookupOrder, campaign)) {
            String name = tool.tool().name();
            Map<String, Object> args = name.equals("lookupOrder") ? Map.of("orderId", "A1234") : Map.of("budget", 250);
            ToolCallEvent call = new ToolCallEvent("r-" + name, "u-1", "s-1", "question", name, args, List.of(),
                    Instant.now());
            when(gateway.find(name)).thenReturn(Optional.of(tool));
            when(gateway.call(eq(tool), anyMap(), anyString())).thenReturn(ok("{\"done\":true}"));
            when(audit.record(eq(call), eq(ToolPolicy.ALLOWED), any()))
                    .thenThrow(new org.apache.kafka.common.errors.TimeoutException("no metadata within max.block.ms"));

            assertThatThrownBy(() -> executor.execute(call))
                    .isInstanceOf(org.apache.kafka.common.errors.TimeoutException.class);
            ToolResultEvent redelivered = executor.execute(call);

            assertThat(redelivered.status()).as(name).isEqualTo(Status.SUCCESS);
            assertThat(redelivered.result()).as(name).containsEntry("done", true);
            verify(gateway, times(1)).call(eq(tool), anyMap(), anyString());
            verify(audit).record(eq(call), eq(ToolPolicy.DUPLICATE), any());
        }
    }

    @Test
    void aReplayWithOtherArgumentsIsAConflictNotTheRecordedResult() {
        when(gateway.find("launchCampaign")).thenReturn(Optional.of(campaign));
        when(gateway.call(any(), anyMap(), anyString())).thenReturn(ok("{\"campaignId\":\"cmp_250\"}"));
        ToolCallEvent first = call("launchCampaign", Map.of("budget", 250));
        ToolCallEvent reproposed = call("launchCampaign", Map.of("budget", 999));

        executor.execute(first);
        ToolResultEvent conflict = executor.execute(reproposed);
        ToolResultEvent replay = executor.execute(call("launchCampaign", Map.of("budget", 250.0)));

        assertThat(conflict.status()).isEqualTo(Status.REJECTED);
        assertThat(conflict.error()).contains("other arguments").contains("250");
        assertThat(conflict.result()).isEmpty();
        verify(audit).record(eq(reproposed), eq(ToolPolicy.ARGUMENT_CONFLICT), any());
        assertThat(replay.status()).isEqualTo(Status.SUCCESS);
        assertThat(replay.result()).containsEntry("campaignId", "cmp_250");
        verify(gateway, times(1)).call(any(), anyMap(), anyString());
    }

    @Test
    void argumentsAreComparedWithoutNullsAndNumberTypes() {
        Map<String, Object> withNull = new HashMap<>();
        withNull.put("budget", 2500.0);
        withNull.put("channel", null);

        assertThat(ToolExecutor.sameArguments(Map.of("budget", 2500), withNull)).isTrue();
        assertThat(ToolExecutor.sameArguments(Map.of("budget", 2500), Map.of("budget", 2500, "channel", "Facebook")))
                .isFalse();
        assertThat(ToolExecutor.sameArguments(Map.of("orderId", "A1234"), Map.of("orderId", "a1234"))).isFalse();
    }

    @Test
    void unknownToolsAreRejectedAndAudited() {
        when(gateway.find("deleteEverything")).thenReturn(Optional.empty());
        ToolCallEvent call = call("deleteEverything", Map.of());

        ToolResultEvent result = executor.execute(call);

        assertThat(result.status()).isEqualTo(Status.REJECTED);
        assertThat(result.error()).contains("not published");
        assertThat(result.sessionId()).isEqualTo("s-1");
        assertThat(result.sources()).containsExactly("doc:1");
        verify(audit).record(eq(call), eq(ToolPolicy.UNKNOWN_TOOL), any());
    }

    @Test
    void anUnreachableToolServerIsReportedAsAnOutage() {
        when(gateway.find("lookupOrder")).thenThrow(new McpUnavailableException("tools/list failed"));
        ToolCallEvent call = call("lookupOrder", Map.of("orderId", "A1234"));

        ToolResultEvent result = executor.execute(call);

        assertThat(result.status()).isEqualTo(Status.ERROR);
        assertThat(result.error()).contains("unavailable").doesNotContain("not published");
        verify(audit).record(eq(call), eq(ToolPolicy.TOOL_SERVER_UNAVAILABLE), any());
    }

    @Test
    void nullOptionalArgumentsAreTreatedAsOmitted() {
        when(gateway.find("launchCampaign")).thenReturn(Optional.of(campaign));
        when(gateway.call(any(), anyMap(), anyString())).thenReturn(McpSchema.CallToolResult.builder()
                .addTextContent("{\"campaignId\":\"cmp_1\"}").isError(false).build());
        Map<String, Object> args = new HashMap<>();
        args.put("budget", 250);
        args.put("channel", null);

        ToolResultEvent result = executor.execute(call("launchCampaign", args));

        assertThat(result.status()).isEqualTo(Status.SUCCESS);
        verify(gateway).call(eq(campaign), eq(Map.of("budget", 250)), eq(ExecutionLedger.idempotencyKey(call("launchCampaign", args))));
    }

    @Test
    void aNullRequiredArgumentIsAnAuditedSchemaViolation() {
        when(gateway.find("launchCampaign")).thenReturn(Optional.of(new McpToolGateway.DiscoveredTool(
                Schemas.tool("launchCampaign", Schemas.LAUNCH_CAMPAIGN), mock(McpSyncClient.class))));
        Map<String, Object> args = new HashMap<>();
        args.put("budget", null);
        ToolCallEvent call = call("launchCampaign", args);

        ToolResultEvent result = executor.execute(call);

        assertThat(result.status()).isEqualTo(Status.REJECTED);
        verify(audit).record(eq(call), eq(ToolPolicy.SCHEMA_VIOLATION), any());
        verify(gateway, never()).call(any(), anyMap(), anyString());
    }

    @Test
    void anUndeclaredNullArgumentIsRejectedAndAuditedAsUnexpected() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(lookupOrder));
        Map<String, Object> args = new HashMap<>();
        args.put("orderId", "A1234");
        args.put("includeCardNumber", null);
        ToolCallEvent call = call("lookupOrder", args);

        ToolResultEvent result = executor.execute(call);

        assertThat(result.status()).isEqualTo(Status.REJECTED);
        assertThat(result.error()).contains("includeCardNumber");
        verify(audit).record(eq(call), eq(ToolPolicy.UNEXPECTED_ARGUMENTS), any());
        verify(gateway, never()).call(any(), anyMap(), anyString());
    }

    @Test
    void theSameRequestIdInAnotherSessionIsAnotherRequest() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(lookupOrder));
        when(gateway.call(any(), anyMap(), anyString())).thenReturn(McpSchema.CallToolResult.builder()
                .addTextContent("{\"orderId\":\"A1234\",\"found\":true}").isError(false).build());
        ToolCallEvent first = call("lookupOrder", Map.of("orderId", "A1234"));
        ToolCallEvent otherSession = new ToolCallEvent("r-1", "u-2", "s-2", "where is my order?", "lookupOrder",
                Map.of("orderId", "B7788"), List.of(), Instant.now());

        executor.execute(first);
        executor.execute(otherSession);

        verify(gateway, times(2)).call(any(), anyMap(), anyString());
        verify(audit, never()).record(any(), eq(ToolPolicy.DUPLICATE), any());
    }

    @Test
    void theSameRequestIdReusedForAnotherQuestionIsAnotherRequest() {
        // The gateway and ai-service forget a requestId after an hour; the ledger keeps it for a day.
        when(gateway.find("launchCampaign")).thenReturn(Optional.of(campaign));
        when(gateway.call(any(), anyMap(), anyString()))
                .thenReturn(McpSchema.CallToolResult.builder().addTextContent("{\"campaignId\":\"cmp_1\"}").isError(false).build())
                .thenReturn(McpSchema.CallToolResult.builder().addTextContent("{\"campaignId\":\"cmp_2\"}").isError(false).build());
        ToolCallEvent first = new ToolCallEvent("r-1", "u-1", "s-1", "launch 2500 on Facebook", "launchCampaign",
                Map.of("budget", 2500), List.of(), Instant.now());
        ToolCallEvent later = new ToolCallEvent("r-1", "u-1", "s-1", "launch 4000 on LinkedIn", "launchCampaign",
                Map.of("budget", 4000), List.of(), Instant.now());

        ToolResultEvent firstResult = executor.execute(first);
        ToolResultEvent laterResult = executor.execute(later);

        assertThat(firstResult.result()).containsEntry("campaignId", "cmp_1");
        assertThat(laterResult.result()).containsEntry("campaignId", "cmp_2");
        assertThat(ExecutionLedger.idempotencyKey(first)).isNotEqualTo(ExecutionLedger.idempotencyKey(later));
        verify(gateway).call(eq(campaign), eq(Map.of("budget", 2500)), eq(ExecutionLedger.idempotencyKey(first)));
        verify(gateway).call(eq(campaign), eq(Map.of("budget", 4000)), eq(ExecutionLedger.idempotencyKey(later)));
        verify(audit, never()).record(any(), eq(ToolPolicy.DUPLICATE), any());
    }

    @Test
    void theIdempotencyKeyNamesTheRequestTheToolAndTheQuestion() {
        ToolCallEvent call = call("launchCampaign", Map.of("budget", 250));

        assertThat(ExecutionLedger.idempotencyKey(call))
                .startsWith("s-1/r-1/launchCampaign/")
                .hasSize("s-1/r-1/launchCampaign/".length() + ExecutionLedger.QUESTION_HASH_LENGTH)
                .isEqualTo(ExecutionLedger.idempotencyKey(call("launchCampaign", Map.of("budget", 999))));
    }

    @Test
    void policyViolationsNeverReachTheServer() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(lookupOrder));
        ToolCallEvent call = call("lookupOrder", Map.of("orderId", 1234));

        ToolResultEvent result = executor.execute(call);

        assertThat(result.status()).isEqualTo(Status.REJECTED);
        verify(gateway, never()).call(any(), anyMap(), anyString());
        verify(audit).record(eq(call), eq(ToolPolicy.SCHEMA_VIOLATION), any());
    }

    @Test
    void successfulCallsParseTheJsonTextContent() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(lookupOrder));
        when(gateway.call(any(), anyMap(), anyString())).thenReturn(McpSchema.CallToolResult.builder()
                .addTextContent("{\"orderId\":\"A1234\",\"found\":true}").isError(false).build());
        ToolCallEvent call = call("lookupOrder", Map.of("orderId", "A1234"));

        ToolResultEvent result = executor.execute(call);

        assertThat(result.status()).isEqualTo(Status.SUCCESS);
        assertThat(result.result()).containsEntry("orderId", "A1234").containsEntry("found", true);
        verify(audit).record(eq(call), eq(ToolPolicy.ALLOWED), eq(result));
    }

    @Test
    void aDuplicateCallForTheSameRequestReplaysTheResultWithoutRunningTheToolAgain() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(lookupOrder));
        when(gateway.call(any(), anyMap(), anyString())).thenReturn(McpSchema.CallToolResult.builder()
                .addTextContent("{\"orderId\":\"A1234\",\"found\":true}").isError(false).build());
        ToolCallEvent call = call("lookupOrder", Map.of("orderId", "A1234"));

        ToolResultEvent first = executor.execute(call);
        ToolResultEvent second = executor.execute(call);

        assertThat(second).isEqualTo(first);
        verify(gateway, times(1)).call(any(), anyMap(), anyString());
        verify(audit).record(eq(call), eq(ToolPolicy.ALLOWED), eq(first));
        verify(audit).record(eq(call), eq(ToolPolicy.DUPLICATE), eq(first));
    }

    @Test
    void toolErrorsAreReportedAsErrors() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(lookupOrder));
        when(gateway.call(any(), anyMap(), anyString())).thenReturn(McpSchema.CallToolResult.builder()
                .addTextContent("orderId must be one letter followed by 4-10 digits").isError(true).build());

        ToolResultEvent result = executor.execute(call("lookupOrder", Map.of("orderId", "x")));

        assertThat(result.status()).isEqualTo(Status.ERROR);
        assertThat(result.error()).contains("orderId must be");
        assertThat(result.result()).isEmpty();
    }

    @Test
    void aReadOnlyToolIsCalledAgainWithTheSameKeyWhenACallGetsNoAnswer() {
        // E.g. the MCP server restarted and dropped the session; the SDK opens a new one on the next call.
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(lookupOrder));
        when(gateway.call(any(), anyMap(), anyString()))
                .thenThrow(new IllegalStateException("MCP session not found"))
                .thenReturn(ok("{\"orderId\":\"A1234\",\"found\":true}"));
        ToolCallEvent call = call("lookupOrder", Map.of("orderId", "A1234"));

        ToolResultEvent result = executor.execute(call);

        assertThat(result.status()).isEqualTo(Status.SUCCESS);
        verify(gateway, times(2)).call(eq(lookupOrder), eq(Map.of("orderId", "A1234")),
                eq(ExecutionLedger.idempotencyKey(call)));
    }

    @Test
    void aToolThatHonoursTheIdempotencyKeyIsCalledAgainWithTheSameKey() {
        when(gateway.find("launchCampaign")).thenReturn(Optional.of(campaign));
        when(gateway.call(any(), anyMap(), anyString()))
                .thenThrow(new IllegalStateException("read timed out"))
                .thenReturn(ok("{\"campaignId\":\"cmp_1\",\"replayed\":true}"));
        ToolCallEvent call = call("launchCampaign", Map.of("budget", 250));

        ToolResultEvent result = executor.execute(call);

        assertThat(result.status()).isEqualTo(Status.SUCCESS);
        verify(gateway, times(2)).call(eq(campaign), eq(Map.of("budget", 250)), eq(ExecutionLedger.idempotencyKey(call)));
    }

    @Test
    void aRepeatableToolThatStaysUnreachableIsTriedAgainOnRedeliveryInsteadOfReplayed() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(lookupOrder));
        when(gateway.call(any(), anyMap(), anyString())).thenThrow(new IllegalStateException("connection refused"));
        ToolCallEvent call = call("lookupOrder", Map.of("orderId", "A1234"));

        ToolResultEvent first = executor.execute(call);
        executor.execute(call);

        assertThat(first.status()).isEqualTo(Status.ERROR);
        assertThat(first.error()).contains("after 3 attempt(s)").doesNotContain("may still have run");
        verify(gateway, times(6)).call(any(), anyMap(), anyString());
        verify(audit, never()).record(any(), eq(ToolPolicy.DUPLICATE), any());
    }

    @Test
    void aToolThatIsNotSafeToRepeatIsCalledOnceAndItsFailureIsReplayed() {
        ToolExecutor withoutKeyTools = new ToolExecutor(gateway, policy, audit, ledger, Schemas.JSON, 3, Duration.ZERO,
                List.of());
        when(gateway.find("launchCampaign")).thenReturn(Optional.of(campaign));
        when(gateway.call(any(), anyMap(), anyString())).thenThrow(new IllegalStateException("read timed out"));
        ToolCallEvent call = call("launchCampaign", Map.of("budget", 250));

        ToolResultEvent first = withoutKeyTools.execute(call);
        ToolResultEvent second = withoutKeyTools.execute(call);

        assertThat(first.error()).contains("after 1 attempt(s)").contains("may still have run");
        assertThat(second).isEqualTo(first);
        verify(gateway, times(1)).call(any(), anyMap(), anyString());
        verify(audit).record(eq(call), eq(ToolPolicy.DUPLICATE), eq(first));
    }

    @Test
    void transportFailuresDoNotLeakExceptionMessages() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(lookupOrder));
        when(gateway.call(any(), anyMap(), anyString())).thenThrow(new IllegalStateException("connection refused to 10.0.0.12:8091"));

        ToolResultEvent result = executor.execute(call("lookupOrder", Map.of("orderId", "A1234")));

        assertThat(result.status()).isEqualTo(Status.ERROR);
        assertThat(result.error()).contains("IllegalStateException").doesNotContain("10.0.0.12");
    }
}
