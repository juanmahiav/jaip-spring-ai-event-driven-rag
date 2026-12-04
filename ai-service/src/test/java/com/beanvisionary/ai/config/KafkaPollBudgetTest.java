package com.beanvisionary.ai.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KafkaPollBudgetTest {

    private static final long SERVERS = 1;
    private static final int PAGES = 3;
    private static final Duration READ = Duration.ofMinutes(5);
    private static final Duration MCP = Duration.ofSeconds(30);
    private static final Duration CHAT = Duration.ofMinutes(5);
    private static final Duration PUBLISH = Duration.ofSeconds(10);
    private static final Duration BACKOFF = Duration.ofSeconds(10);

    @Test
    void kafkaDefaultsDoNotFitAFiveMinuteChatTimeout() {
        // The configuration before the fix: no consumer settings, so 500 records per poll within 5 minutes.
        assertThatThrownBy(() -> new KafkaPollBudget(new KafkaProperties(), SERVERS, PAGES,
                        READ, MCP, CHAT, PUBLISH, BACKOFF))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("ai-service");
    }

    @Test
    void oneRecordPerPollWithinFifteenMinutesFits() {
        assertThatCode(() -> new KafkaPollBudget(shipped(), SERVERS, PAGES, READ, MCP, CHAT, PUBLISH, BACKOFF))
                .doesNotThrowAnyException();
    }

    @Test
    void aLongerReadTimeoutFromTheEnvironmentStopsStartup() {
        // OLLAMA_READ_TIMEOUT=20m
        assertThatThrownBy(() -> new KafkaPollBudget(shipped(), SERVERS, PAGES,
                        Duration.ofMinutes(20), MCP, CHAT, PUBLISH, BACKOFF))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aModelCallWithoutReadTimeoutIsNotAccepted() {
        assertThatThrownBy(() -> new KafkaPollBudget(shipped(), SERVERS, PAGES, null, MCP, CHAT, PUBLISH, BACKOFF))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("read-timeout");
    }

    @Test
    void aRetryPauseLongerThanTheRemainingTimeStopsStartup() {
        assertThatThrownBy(() -> new KafkaPollBudget(shipped(), SERVERS, PAGES,
                        READ, MCP, CHAT, PUBLISH, Duration.ofMinutes(5)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aRawConsumerOverrideIsChecked() {
        // The typed setting says 15 minutes, but spring.kafka.consumer.properties wins in the Kafka client.
        KafkaProperties kafka = shipped();
        kafka.getConsumer().getProperties().put("max.poll.interval.ms", "30000");

        assertThatThrownBy(() -> new KafkaPollBudget(kafka, SERVERS, PAGES, READ, MCP, CHAT, PUBLISH, BACKOFF))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("PT30S");
    }

    @Test
    void aRawMaxBlockOverrideForAllClientsIsCounted() {
        // spring.kafka.properties applies to producers too: 60 s more per publication than the shipped 10 s.
        KafkaProperties kafka = shipped();
        kafka.getProducer().getProperties().remove("max.block.ms");
        kafka.getProperties().put("max.block.ms", "120000");

        assertThatThrownBy(() -> new KafkaPollBudget(kafka, SERVERS, PAGES, READ, MCP, CHAT, PUBLISH, BACKOFF))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void everyMcpServerAndCatalogPageCounts() {
        // Shipped: 1 server × (initialize + 3 pages) × 30 s = 2 min of discovery, 12 min 50 s in all.
        assertThatThrownBy(() -> new KafkaPollBudget(shipped(), 3, PAGES, READ, MCP, CHAT, PUBLISH, BACKOFF))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new KafkaPollBudget(shipped(), SERVERS, 10, READ, MCP, CHAT, PUBLISH, BACKOFF))
                .isInstanceOf(IllegalStateException.class);
    }

    /** The values of application.yml. */
    private static KafkaProperties shipped() {
        KafkaProperties kafka = new KafkaProperties();
        kafka.getConsumer().setMaxPollRecords(1);
        kafka.getConsumer().setMaxPollInterval(Duration.ofMinutes(15));
        kafka.getProducer().getProperties().put("max.block.ms", "10000");
        return kafka;
    }
}
