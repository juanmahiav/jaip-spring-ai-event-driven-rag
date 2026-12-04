package com.beanvisionary.common;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PollBudgetTest {

    @Test
    void aTimeoutEqualToThePollIntervalDoesNotFit() {
        // v0.3.0 before the fix: a 5 minute chat timeout plus retrieval, with Kafka's 5 minute default interval.
        Duration record = Duration.ofMinutes(5).plusSeconds(1);

        assertThatThrownBy(() -> PollBudget.requireWithin("ai-service", 1, null, record))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ai-service").hasMessageContaining("max-poll-records=1");
    }

    @Test
    void everyRecordOfAPollCounts() {
        // Kafka's default of 500 records per poll: 500 × 2 s is longer than 10 minutes.
        assertThatThrownBy(() -> PollBudget.requireWithin("tool-service", null, Duration.ofMinutes(10),
                Duration.ofSeconds(2)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aPollThatEndsBeforeTheIntervalFits() {
        assertThatCode(() -> PollBudget.requireWithin("ai-service", 1, Duration.ofMinutes(15),
                Duration.ofMinutes(11).plusSeconds(30)))
                .doesNotThrowAnyException();
    }

    @Test
    void anUnsetMaxBlockIsKafkasDefault() {
        assertThat(PollBudget.maxBlock(null)).isEqualTo(Duration.ofSeconds(60));
        assertThat(PollBudget.maxBlock("10000")).isEqualTo(Duration.ofSeconds(10));
    }
}
