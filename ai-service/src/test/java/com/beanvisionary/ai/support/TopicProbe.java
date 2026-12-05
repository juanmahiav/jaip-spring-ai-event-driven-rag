package com.beanvisionary.ai.support;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** Reads typed records from a topic in tests, using the same JSON contract as the services. */
public final class TopicProbe implements AutoCloseable {

    public static final String TYPE_MAPPING = "chatrequest:com.beanvisionary.common.ChatRequest,"
            + "chatresponse:com.beanvisionary.common.ChatResponse,toolcall:com.beanvisionary.common.ToolCallEvent,"
            + "toolresult:com.beanvisionary.common.ToolResultEvent,toolaudit:com.beanvisionary.common.ToolAuditEvent";

    private final Consumer<String, Object> consumer;
    private final List<Object> seen = new ArrayList<>();

    public TopicProbe(String bootstrapServers, String topic) {
        Map<String, Object> props = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ConsumerConfig.GROUP_ID_CONFIG, "probe-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, JacksonJsonDeserializer.class,
                JacksonJsonDeserializer.TRUSTED_PACKAGES, "com.beanvisionary.common",
                JacksonJsonDeserializer.TYPE_MAPPINGS, TYPE_MAPPING);
        this.consumer = new DefaultKafkaConsumerFactory<String, Object>(props).createConsumer();
        this.consumer.subscribe(List.of(topic));
    }

    /** Waits for the first record of the given type matching the predicate. */
    public <T> T await(Class<T> type, Predicate<T> predicate, Duration timeout) {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            for (Object value : seen) {
                if (type.isInstance(value) && predicate.test(type.cast(value))) {
                    return type.cast(value);
                }
            }
            for (ConsumerRecord<String, Object> record : consumer.poll(Duration.ofMillis(250))) {
                seen.add(record.value());
            }
        }
        throw new AssertionError("No matching " + type.getSimpleName() + " within " + timeout + "; seen: " + seen);
    }

    /** All records of a type seen so far that match the predicate (after polling for {@code wait}). */
    public <T> List<T> all(Class<T> type, Predicate<T> predicate, Duration wait) {
        Instant deadline = Instant.now().plus(wait);
        while (Instant.now().isBefore(deadline)) {
            consumer.poll(Duration.ofMillis(250)).forEach(r -> seen.add(r.value()));
        }
        return seen.stream().filter(type::isInstance).map(type::cast).filter(predicate).toList();
    }

    @Override
    public void close() {
        consumer.close();
    }
}
