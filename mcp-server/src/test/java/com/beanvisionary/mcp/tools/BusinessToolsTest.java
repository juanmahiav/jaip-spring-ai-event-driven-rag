package com.beanvisionary.mcp.tools;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BusinessToolsTest {

    private final BusinessTools tools = new BusinessTools(JsonMapper.builder().build(), 10_000);

    @Test
    void lookupOrderReturnsTheOrderFromTheDataFile() {
        OrderLookupResult result = tools.lookupOrder("a1234");

        assertThat(result.found()).isTrue();
        assertThat(result.orderId()).isEqualTo("A1234");
        assertThat(result.order().status()).isEqualTo("SHIPPED");
        assertThat(result.order().items()).hasSize(2);
    }

    @Test
    void lookupOrderReportsUnknownOrders() {
        OrderLookupResult result = tools.lookupOrder("Z9999");

        assertThat(result.found()).isFalse();
        assertThat(result.order()).isNull();
    }

    @Test
    void lookupOrderRejectsMalformedIds() {
        assertThatThrownBy(() -> tools.lookupOrder("1234; DROP TABLE")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void launchCampaignSchedulesWithinBudget() {
        CampaignLaunchResult result = tools.launchCampaign(500.0, "LinkedIn", 42, null);

        assertThat(result.status()).isEqualTo("SCHEDULED");
        assertThat(result.campaignId()).startsWith("cmp_");
        assertThat(result.budget()).isEqualTo(500.0);
    }

    @Test
    void launchCampaignEnforcesBudgetLimits() {
        assertThatThrownBy(() -> tools.launchCampaign(0.0, null, null, null)).hasMessageContaining("greater than 0");
        assertThatThrownBy(() -> tools.launchCampaign(50_000.0, null, null, null)).hasMessageContaining("maximum");
    }

    @Test
    void checkSanctionsListValidatesLength() {
        assertThatThrownBy(() -> tools.checkSanctionsList("x")).isInstanceOf(IllegalArgumentException.class);
        assertThat(tools.checkSanctionsList("John Danger").match()).isTrue();
    }
}
