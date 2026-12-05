package com.beanvisionary.mcp.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SanctionsScreeningTest {

    private final SanctionsScreening screening = new SanctionsScreening(List.of("acme shell co", "jane rogue", "john danger"));

    @Test
    void exactMatchIgnoresCaseAccentsAndPunctuation() {
        SanctionsCheckResult result = screening.screen("  Jóhn   DANGER. ");

        assertThat(result.match()).isTrue();
        assertThat(result.rule()).isEqualTo(SanctionsScreening.RULE_EXACT);
        assertThat(result.score()).isEqualTo(1.0);
        assertThat(result.matchedEntry()).isEqualTo("john danger");
    }

    @Test
    void tokenSetMatchHandlesReorderedNames() {
        SanctionsCheckResult result = screening.screen("Danger, John");

        assertThat(result.match()).isTrue();
        assertThat(result.rule()).isEqualTo(SanctionsScreening.RULE_TOKEN_SET);
    }

    @ParameterizedTest
    @ValueSource(strings = {"jane", "John", "acme", "John Dangerfield", "Mary Smith"})
    void partialOrDifferentNamesAreNotHits(String name) {
        SanctionsCheckResult result = screening.screen(name);

        assertThat(result.match()).isFalse();
        assertThat(result.rule()).isEqualTo(SanctionsScreening.RULE_NO_HIT);
        assertThat(result.matchedEntry()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "!!!"})
    void namesWithoutLettersAreRejected(String name) {
        assertThatThrownBy(() -> screening.screen(name)).isInstanceOf(IllegalArgumentException.class);
    }
}
