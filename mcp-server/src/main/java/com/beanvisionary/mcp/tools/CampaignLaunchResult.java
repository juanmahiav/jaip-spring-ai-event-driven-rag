package com.beanvisionary.mcp.tools;

/**
 * Result of {@code launchCampaign}.
 *
 * @param replayed true if the campaign had already been launched with the same idempotency key and this call did
 *                 not launch another one
 */
public record CampaignLaunchResult(String campaignId, String status, double budget, String channel, Integer audienceId,
                                   String creative, boolean replayed) {

    CampaignLaunchResult asReplay() {
        return new CampaignLaunchResult(campaignId, status, budget, channel, audienceId, creative, true);
    }
}
