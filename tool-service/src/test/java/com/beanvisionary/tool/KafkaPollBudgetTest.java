package com.beanvisionary.tool;

import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KafkaPollBudgetTest {

    private static final Duration MCP = Duration.ofSeconds(30);
    private static final Duration PUBLISH = Duration.ofSeconds(10);
    private static final Duration BACKOFF = Duration.ofSeconds(1);

    @Test
    void theShippedSettingsFit() {
        // 1 server × (initialize + 3 pages) × 30 s, 3 attempts × 30 s + 2 × 1 s, audit and result: 4 min 2 s.
        assertThatCode(() -> new KafkaPollBudget(shipped(), 1, 3, MCP, PUBLISH, 3, BACKOFF))
                .doesNotThrowAnyException();
    }

    @Test
    void everyMcpServerAndCatalogPageCounts() {
        // 5 servers × 4 requests × 30 s is already the whole 10 minute interval.
        assertThatThrownBy(() -> new KafkaPollBudget(shipped(), 5, 3, MCP, PUBLISH, 3, BACKOFF))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("tool-service");
        assertThatThrownBy(() -> new KafkaPollBudget(shipped(), 1, 20, MCP, PUBLISH, 3, BACKOFF))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aRawConsumerOverrideIsChecked() {
        KafkaProperties kafka = shipped();
        kafka.getConsumer().getProperties().put("max.poll.interval.ms", "120000");

        assertThatThrownBy(() -> new KafkaPollBudget(kafka, 1, 3, MCP, PUBLISH, 3, BACKOFF))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("PT2M");
    }

    /** The values of application.yml. */
    private static KafkaProperties shipped() {
        KafkaProperties kafka = new KafkaProperties();
        kafka.getConsumer().setMaxPollRecords(1);
        kafka.getConsumer().setMaxPollInterval(Duration.ofMinutes(10));
        kafka.getProducer().getProperties().put("max.block.ms", "10000");
        return kafka;
    }
}
