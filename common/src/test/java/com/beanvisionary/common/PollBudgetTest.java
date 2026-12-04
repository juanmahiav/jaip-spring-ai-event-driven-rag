package com.beanvisionary.common;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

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
        assertThat(PollBudget.maxBlock(Map.of())).isEqualTo(Duration.ofSeconds(60));
        assertThat(PollBudget.maxBlock(Map.of("max.block.ms", "10000"))).isEqualTo(Duration.ofSeconds(10));
        assertThat(PollBudget.maxBlock(Map.of("max.block.ms", 10000))).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void theEffectiveConsumerSettingsAreRead() {
        // Boot passes typed settings as numbers and raw overrides as text; both are what the consumer uses.
        assertThatCode(() -> PollBudget.requireWithin("ai-service",
                Map.of("max.poll.records", 1, "max.poll.interval.ms", 900_000), Duration.ofMinutes(11)))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> PollBudget.requireWithin("ai-service",
                Map.of("max.poll.records", "1", "max.poll.interval.ms", "30000"), Duration.ofMinutes(11)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("PT30S");
        assertThatThrownBy(() -> PollBudget.requireWithin("ai-service",
                Map.of("max.poll.interval.ms", 900_000), Duration.ofSeconds(2)))
                .as("unset max.poll.records is Kafka's 500").isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aSettingThatIsNotANumberIsReported() {
        assertThatThrownBy(() -> PollBudget.maxBlock(Map.of("max.block.ms", "10s")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("max.block.ms");
    }
}
