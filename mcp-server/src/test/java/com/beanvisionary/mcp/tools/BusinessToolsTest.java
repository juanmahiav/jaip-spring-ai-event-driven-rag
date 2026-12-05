package com.beanvisionary.mcp.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.mcp.annotation.McpMeta;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BusinessToolsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    Path dir;

    private BusinessTools tools() {
        return new BusinessTools(JSON, new CampaignStore(JSON, dir.resolve("campaigns.json")), 10_000);
    }

    private static McpMeta key(String key) {
        return new McpMeta(Map.of(BusinessTools.IDEMPOTENCY_KEY_META, key));
    }

    @Test
    void lookupOrderReturnsTheOrderFromTheDataFile() {
        OrderLookupResult result = tools().lookupOrder("a1234");

        assertThat(result.found()).isTrue();
        assertThat(result.orderId()).isEqualTo("A1234");
        assertThat(result.order().status()).isEqualTo("SHIPPED");
        assertThat(result.order().items()).hasSize(2);
    }

    @Test
    void lookupOrderReportsUnknownOrders() {
        OrderLookupResult result = tools().lookupOrder("Z9999");

        assertThat(result.found()).isFalse();
        assertThat(result.order()).isNull();
    }

    @Test
    void lookupOrderRejectsMalformedIds() {
        assertThatThrownBy(() -> tools().lookupOrder("1234; DROP TABLE")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void launchCampaignSchedulesWithinBudget() {
        CampaignLaunchResult result = tools().launchCampaign(500.0, "LinkedIn", 42, null, null);

        assertThat(result.status()).isEqualTo("SCHEDULED");
        assertThat(result.campaignId()).startsWith("cmp_");
        assertThat(result.budget()).isEqualTo(500.0);
    }

    @Test
    void launchCampaignEnforcesBudgetLimits() {
        BusinessTools tools = tools();
        assertThatThrownBy(() -> tools.launchCampaign(0.0, null, null, null, null)).hasMessageContaining("greater than 0");
        assertThatThrownBy(() -> tools.launchCampaign(50_000.0, null, null, null, null)).hasMessageContaining("maximum");
    }

    @Test
    void theSameIdempotencyKeyLaunchesOneCampaignAlsoAfterARestart() {
        CampaignLaunchResult first = tools().launchCampaign(500.0, "LinkedIn", 42, null, key("s1/r1/launchCampaign"));
        // A new instance reads the store file: same as a redelivered call after a restart.
        CampaignLaunchResult again = tools().launchCampaign(500.0, "LinkedIn", 42, null, key("s1/r1/launchCampaign"));
        CampaignLaunchResult other = tools().launchCampaign(500.0, "LinkedIn", 42, null, key("s2/r1/launchCampaign"));

        assertThat(first.replayed()).isFalse();
        assertThat(again.campaignId()).isEqualTo(first.campaignId());
        assertThat(again.replayed()).isTrue();
        assertThat(other.campaignId()).isNotEqualTo(first.campaignId());
    }

    @Test
    void aKeyRepeatedWithOtherArgumentsIsRejectedAndLaunchesNothing() {
        CampaignLaunchResult first = tools().launchCampaign(2500.0, "Facebook", 7, "CR-1", key("s1/r3/launchCampaign"));

        assertThatThrownBy(() -> tools().launchCampaign(4000.0, "LinkedIn", 9, "CR-2", key("s1/r3/launchCampaign")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(first.campaignId()).hasMessageContaining("new key");
        CampaignLaunchResult again = tools().launchCampaign(2500.0, "Facebook", 7, "CR-1", key("s1/r3/launchCampaign"));
        assertThat(again.campaignId()).isEqualTo(first.campaignId());
        assertThat(again.replayed()).isTrue();
    }

    @Test
    void aRejectedLaunchIsNotRecordedUnderItsKey() {
        BusinessTools tools = tools();
        assertThatThrownBy(() -> tools.launchCampaign(50_000.0, null, null, null, key("s1/r2/launchCampaign")))
                .hasMessageContaining("maximum");

        assertThat(tools.launchCampaign(800.0, null, null, null, key("s1/r2/launchCampaign")).replayed()).isFalse();
    }

    @Test
    void withoutAKeyEveryCallLaunchesACampaign() {
        BusinessTools tools = tools();

        assertThat(tools.launchCampaign(500.0, null, null, null, null).campaignId())
                .isNotEqualTo(tools.launchCampaign(500.0, null, null, null, new McpMeta(null)).campaignId());
    }

    @Test
    void checkSanctionsListValidatesLength() {
        assertThatThrownBy(() -> tools().checkSanctionsList("x")).isInstanceOf(IllegalArgumentException.class);
        assertThat(tools().checkSanctionsList("John Danger").match()).isTrue();
    }
}
