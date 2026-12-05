package com.beanvisionary.mcp.tools;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Screens a name against a sanctions list.
 * <p>
 * Names are normalised (case, accents, punctuation, whitespace) before comparing. A hit requires either the same
 * normalised string ({@code exact}) or the same set of name tokens in any order ({@code token-set}). Partial
 * matches such as a single first name are deliberately <em>not</em> hits: substring matching produced false
 * positives in v0.2.0 (an empty name matched every entry).
 */
public final class SanctionsScreening {

    public static final String RULE_EXACT = "exact";
    public static final String RULE_TOKEN_SET = "token-set";
    public static final String RULE_NO_HIT = "no-hit";

    private final List<String> entries;

    public SanctionsScreening(List<String> entries) {
        this.entries = entries.stream().map(SanctionsScreening::normalize).filter(s -> !s.isEmpty()).toList();
    }

    public SanctionsCheckResult screen(String name) {
        String candidate = normalize(name);
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException("name must contain at least one letter or digit");
        }
        Optional<String> exact = entries.stream().filter(candidate::equals).findFirst();
        if (exact.isPresent()) {
            return new SanctionsCheckResult(name, true, 1.0, RULE_EXACT, exact.get());
        }
        Set<String> candidateTokens = tokens(candidate);
        Optional<String> tokenSet = entries.stream().filter(e -> tokens(e).equals(candidateTokens)).findFirst();
        if (tokenSet.isPresent()) {
            return new SanctionsCheckResult(name, true, 0.95, RULE_TOKEN_SET, tokenSet.get());
        }
        return new SanctionsCheckResult(name, false, 0.0, RULE_NO_HIT, null);
    }

    static String normalize(String value) {
        if (value == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return decomposed.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .trim();
    }

    private static Set<String> tokens(String normalized) {
        return Arrays.stream(normalized.split(" ")).filter(t -> !t.isBlank()).collect(Collectors.toSet());
    }
}
