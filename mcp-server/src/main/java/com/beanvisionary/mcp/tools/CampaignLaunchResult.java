package com.beanvisionary.mcp.tools;

/** Result of {@code launchCampaign}. */
public record CampaignLaunchResult(String campaignId, String status, double budget, String channel, Integer audienceId,
                                   String creative) {
}
