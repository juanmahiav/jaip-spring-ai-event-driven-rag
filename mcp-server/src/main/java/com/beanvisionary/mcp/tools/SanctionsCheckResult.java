package com.beanvisionary.mcp.tools;

/** Result of {@code checkSanctionsList}. {@code matchedEntry} is the normalised list entry, null when no hit. */
public record SanctionsCheckResult(String name, boolean match, double score, String rule, String matchedEntry) {
}
