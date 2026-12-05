package com.beanvisionary.common;

import java.time.Duration;
import java.util.Map;

/**
 * Kafka's limit for a listener that processes the records of a poll one after another on the polling thread.
 * <p>
 * If two polls are more than {@code max.poll.interval.ms} apart, the consumer leaves its group, its offset commit
 * fails and the records of that poll are delivered again, also those that were completed. A slow model or tool server
 * would then make the same record run again and again. Each service adds up the timeouts on the path of one record
 * and checks at startup, with this class, that a full poll fits the interval.
 * <p>
 * The settings are read from the properties the Kafka clients are built with ({@code KafkaProperties
 * .buildConsumerProperties()} / {@code buildProducerProperties()}), so a raw override such as
 * {@code spring.kafka.consumer.properties.max.poll.interval.ms} counts, as it does for the client.
 */
public final class PollBudget {

    /** Kafka's default {@code max.poll.records}. */
    public static final int KAFKA_DEFAULT_MAX_POLL_RECORDS = 500;
    /** Kafka's default {@code max.poll.interval.ms}. */
    public static final Duration KAFKA_DEFAULT_MAX_POLL_INTERVAL = Duration.ofMinutes(5);
    /** Kafka's default {@code max.block.ms}: how long {@code send()} may wait for broker metadata. */
    public static final Duration KAFKA_DEFAULT_MAX_BLOCK = Duration.ofSeconds(60);

    private PollBudget() {
    }

    /**
     * @param listener           name used in the error message
     * @param maxPollRecords     records returned by one poll ({@code max.poll.records}); null for Kafka's default
     * @param maxPollInterval    {@code max.poll.interval.ms}; null for Kafka's default
     * @param worstCasePerRecord upper bound of the time spent on one record (every timeout on its path)
     * @throws IllegalStateException if a full poll ({@code maxPollRecords × worstCasePerRecord}) does not fit the interval
     */
    public static void requireWithin(String listener, Integer maxPollRecords, Duration maxPollInterval,
                                     Duration worstCasePerRecord) {
        int records = maxPollRecords != null ? maxPollRecords : KAFKA_DEFAULT_MAX_POLL_RECORDS;
        Duration interval = maxPollInterval != null ? maxPollInterval : KAFKA_DEFAULT_MAX_POLL_INTERVAL;
        Duration fullPoll = worstCasePerRecord.multipliedBy(records);
        if (fullPoll.compareTo(interval) >= 0) {
            throw new IllegalStateException(("%s: a poll returns up to %d record(s) of up to %s each (%s in all), which "
                    + "does not fit max.poll.interval.ms (%s): Kafka would deliver a record again while it is still being "
                    + "processed. Lower the timeouts, or set spring.kafka.consumer.max-poll-records=1 and raise "
                    + "spring.kafka.consumer.max-poll-interval.")
                    .formatted(listener, records, worstCasePerRecord, fullPoll, interval));
        }
    }

    /**
     * As {@link #requireWithin(String, Integer, Duration, Duration)}, with {@code max.poll.records} and
     * {@code max.poll.interval.ms} taken from the effective consumer properties.
     */
    public static void requireWithin(String listener, Map<String, ?> consumerProperties, Duration worstCasePerRecord) {
        Long records = number(consumerProperties, "max.poll.records");
        Long intervalMs = number(consumerProperties, "max.poll.interval.ms");
        requireWithin(listener, records == null ? null : Math.toIntExact(records),
                intervalMs == null ? null : Duration.ofMillis(intervalMs), worstCasePerRecord);
    }

    /** {@code max.block.ms} of the effective producer properties, or Kafka's default when unset. */
    public static Duration maxBlock(Map<String, ?> producerProperties) {
        Long ms = number(producerProperties, "max.block.ms");
        return ms == null ? KAFKA_DEFAULT_MAX_BLOCK : Duration.ofMillis(ms);
    }

    /** A numeric client setting as Kafka reads it: a number, or text holding one (raw overrides arrive as text). */
    private static Long number(Map<String, ?> properties, String name) {
        Object value = properties.get(name);
        try {
            return switch (value) {
                case null -> null;
                case Number n -> n.longValue();
                case String s -> Long.parseLong(s.trim());
                default -> throw new IllegalStateException(name + " is not a number: " + value);
            };
        } catch (NumberFormatException e) {
            throw new IllegalStateException(name + " is not a number: '" + value + "'", e);
        }
    }
}
