package com.beanvisionary.tool;

import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ToolPolicyTest {

    private final ToolPolicy policy = new ToolPolicy(List.of("lookupOrder", "launchCampaign"), Schemas.JSON);
    private final McpSchema.Tool launchCampaign = Schemas.tool("launchCampaign", Schemas.LAUNCH_CAMPAIGN);

    @Test
    void validCallsAreAllowed() {
        ToolPolicy.Decision decision = policy.evaluate(launchCampaign,
                Map.of("budget", 2000, "channel", "LinkedIn", "audienceId", 42));

        assertThat(decision.isAllowed()).isTrue();
    }

    @Test
    void toolsOutsideTheAllowlistAreRejected() {
        ToolPolicy.Decision decision = policy.evaluate(Schemas.tool("checkSanctionsList", Schemas.LOOKUP_ORDER),
                Map.of("orderId", "A1234"));

        assertThat(decision.code()).isEqualTo(ToolPolicy.NOT_ALLOWLISTED);
    }

    @Test
    void anEmptyAllowlistRejectsEveryTool() {
        ToolPolicy closed = new ToolPolicy(List.of(""), Schemas.JSON);

        assertThat(closed.evaluate(launchCampaign, Map.of("budget", 100)).code()).isEqualTo(ToolPolicy.NOT_ALLOWLISTED);
    }

    @Test
    void undeclaredArgumentsAreRejected() {
        ToolPolicy.Decision decision = policy.evaluate(launchCampaign, Map.of("budget", 100, "approvedBy", "CFO"));

        assertThat(decision.code()).isEqualTo(ToolPolicy.UNEXPECTED_ARGUMENTS);
        assertThat(decision.reason()).contains("approvedBy");
    }

    @Test
    void undeclaredArgumentsAreRejectedEvenWithANullValue() {
        Map<String, Object> args = new HashMap<>();
        args.put("budget", 100);
        args.put("approvedBy", null);

        ToolPolicy.Decision decision = policy.evaluate(launchCampaign, args);

        assertThat(decision.code()).isEqualTo(ToolPolicy.UNEXPECTED_ARGUMENTS);
        assertThat(decision.reason()).contains("approvedBy");
    }

    @Test
    void aNullDeclaredOptionalArgumentCountsAsOmitted() {
        Map<String, Object> args = new HashMap<>();
        args.put("budget", 100);
        args.put("channel", null);

        assertThat(policy.evaluate(launchCampaign, args).isAllowed()).isTrue();
    }

    @Test
    void wrongTypesAreRejected() {
        ToolPolicy.Decision decision = policy.evaluate(launchCampaign, Map.of("budget", "two thousand"));

        assertThat(decision.code()).isEqualTo(ToolPolicy.SCHEMA_VIOLATION);
    }

    @Test
    void missingRequiredArgumentsAreRejected() {
        ToolPolicy.Decision decision = policy.evaluate(launchCampaign, Map.of("channel", "LinkedIn"));

        assertThat(decision.code()).isEqualTo(ToolPolicy.SCHEMA_VIOLATION);
        assertThat(decision.reason()).contains("budget");
    }
}
