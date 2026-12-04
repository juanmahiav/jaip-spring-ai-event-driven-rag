package com.beanvisionary.mcp.tools;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpMeta;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The business tools exposed over MCP ({@code tools/list}, {@code tools/call}).
 * <p>
 * The data comes from {@code classpath:data/*.json}. Arguments are validated here as well as in tool-service, so
 * the server stays safe when it is called by other MCP clients.
 */
@Component
public class BusinessTools {

    private static final Logger log = LoggerFactory.getLogger(BusinessTools.class);
    private static final Pattern ORDER_ID = Pattern.compile("^[A-Za-z]\\d{4,10}$");
    /**
     * Request {@code _meta} entry with the caller's idempotency key. tool-service sends
     * {@code <sessionId>/<requestId>/<tool>/<question hash>}; other clients may omit it.
     */
    public static final String IDEMPOTENCY_KEY_META = "com.beanvisionary/idempotency-key";

    private final Map<String, Order> orders;
    private final SanctionsScreening screening;
    private final CampaignStore campaigns;
    private final double maxCampaignBudget;

    public BusinessTools(JsonMapper jsonMapper, CampaignStore campaigns,
                         @Value("${app.campaigns.max-budget:10000}") double maxCampaignBudget) {
        this.orders = read(jsonMapper, "data/orders.json", new TypeReference<>() {});
        this.screening = new SanctionsScreening(read(jsonMapper, "data/sanctions.json", new TypeReference<List<String>>() {}));
        this.campaigns = campaigns;
        this.maxCampaignBudget = maxCampaignBudget;
    }

    @McpTool(name = "checkSanctionsList",
            description = "Screen a person or company name against the sanctions list. "
                    + "Use it when the user asks whether someone is sanctioned or can be onboarded.",
            annotations = @McpTool.McpAnnotations(title = "Sanctions screening", readOnlyHint = true,
                    destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public SanctionsCheckResult checkSanctionsList(
            @McpToolParam(description = "Full name of the person or company to screen, e.g. 'John Danger'",
                    required = true) String name) {
        requireLength("name", name, 2, 200);
        SanctionsCheckResult result = screening.screen(name);
        log.info("checkSanctionsList match={} rule={}", result.match(), result.rule());
        return result;
    }

    @McpTool(name = "lookupOrder",
            description = "Look up the status, total and items of an order by its id.",
            annotations = @McpTool.McpAnnotations(title = "Order lookup", readOnlyHint = true,
                    destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public OrderLookupResult lookupOrder(
            @McpToolParam(description = "Order id: one letter followed by 4-10 digits, e.g. 'A1234'",
                    required = true) String orderId) {
        if (orderId == null || !ORDER_ID.matcher(orderId.trim()).matches()) {
            throw new IllegalArgumentException("orderId must be one letter followed by 4-10 digits");
        }
        String id = orderId.trim().toUpperCase(Locale.ROOT);
        Order order = orders.get(id);
        return new OrderLookupResult(id, order != null, order);
    }

    /**
     * Not idempotent by itself: every call schedules a new campaign. A caller that sends an idempotency key in the
     * request {@code _meta} ({@value #IDEMPOTENCY_KEY_META}) gets at most one campaign per key, also across restarts
     * ({@link CampaignStore}). A repeated key with the same arguments returns the recorded campaign with
     * {@code replayed: true}; with other arguments it is rejected, so a different campaign is never answered with the
     * one recorded under the key.
     */
    @McpTool(name = "launchCampaign",
            description = "Schedule a marketing campaign. Only call it when the user explicitly asks to launch "
                    + "or create a campaign and gives a budget.",
            annotations = @McpTool.McpAnnotations(title = "Launch campaign", readOnlyHint = false,
                    destructiveHint = false, idempotentHint = false, openWorldHint = false))
    public CampaignLaunchResult launchCampaign(
            @McpToolParam(description = "Campaign budget in US dollars, greater than 0", required = true) Double budget,
            @McpToolParam(description = "Marketing channel, e.g. 'LinkedIn' or 'Facebook'", required = false) String channel,
            @McpToolParam(description = "Target audience id", required = false) Integer audienceId,
            @McpToolParam(description = "Creative asset identifier", required = false) String creative,
            McpMeta meta) {
        Object key = meta == null || meta.meta() == null ? null : meta.meta().get(IDEMPOTENCY_KEY_META);
        if (key == null) {
            return launch(budget, channel, audienceId, creative);
        }
        String idempotencyKey = key.toString();
        if (idempotencyKey.isBlank() || idempotencyKey.length() > 200) {
            throw new IllegalArgumentException("the idempotency key must have 1-200 characters");
        }
        CampaignLaunchResult result = campaigns.launchOnce(idempotencyKey,
                () -> launch(budget, channel, audienceId, creative));
        if (result.replayed()) {
            if (!sameArguments(result, budget, channel, audienceId, creative)) {
                log.warn("launchCampaign key {} repeated with different arguments; rejected (campaign {} was launched "
                        + "with the key)", idempotencyKey, result.campaignId());
                throw new IllegalArgumentException("this idempotency key was already used to launch campaign "
                        + result.campaignId() + " with other arguments; a different campaign needs a new key");
            }
            log.info("launchCampaign replayed campaignId={} for idempotency key {}", result.campaignId(), idempotencyKey);
        }
        return result;
    }

    private CampaignLaunchResult launch(Double budget, String channel, Integer audienceId, String creative) {
        if (budget == null || budget <= 0) {
            throw new IllegalArgumentException("budget must be greater than 0");
        }
        if (budget > maxCampaignBudget) {
            throw new IllegalArgumentException("budget exceeds the maximum allowed (" + maxCampaignBudget + ")");
        }
        String campaignId = "cmp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase(Locale.ROOT);
        log.info("launchCampaign campaignId={} budget={} channel={}", campaignId, budget, channel);
        return new CampaignLaunchResult(campaignId, "SCHEDULED", budget, channel, audienceId, creative, false);
    }

    private static boolean sameArguments(CampaignLaunchResult recorded, Double budget, String channel,
                                         Integer audienceId, String creative) {
        return budget != null && recorded.budget() == budget && Objects.equals(recorded.channel(), channel)
                && Objects.equals(recorded.audienceId(), audienceId) && Objects.equals(recorded.creative(), creative);
    }

    private static void requireLength(String field, String value, int min, int max) {
        int length = value == null ? 0 : value.trim().length();
        if (length < min || length > max) {
            throw new IllegalArgumentException(field + " must be between " + min + " and " + max + " characters");
        }
    }

    private static <T> T read(JsonMapper jsonMapper, String path, TypeReference<T> type) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return jsonMapper.readValue(in, type);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + path, e);
        }
    }
}
