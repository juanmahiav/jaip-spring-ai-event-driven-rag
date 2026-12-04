package com.beanvisionary.common;

import java.time.Duration;

/**
 * Kafka's limit for a listener that processes the records of a poll one after another on the polling thread.
 * <p>
 * If two polls are more than {@code max.poll.interval.ms} apart, the consumer leaves its group, its offset commit
 * fails and the records of that poll are delivered again, also those that were completed. A slow model or tool server
 * would then make the same record run again and again. Each service adds up the timeouts on the path of one record
 * and checks at startup, with this class, that a full poll fits the interval.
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

    /** {@code max.block.ms} as configured ({@code spring.kafka.producer.properties}), or Kafka's default when unset. */
    public static Duration maxBlock(String maxBlockMs) {
        return maxBlockMs == null || maxBlockMs.isBlank()
                ? KAFKA_DEFAULT_MAX_BLOCK : Duration.ofMillis(Long.parseLong(maxBlockMs.trim()));
    }
}
