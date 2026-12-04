package com.beanvisionary.ai.config;

import com.beanvisionary.ai.chat.FailedRecordAnswerer;
import com.beanvisionary.common.KafkaTopics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

import java.time.Duration;

/**
 * Topics are declared here so they exist with the expected settings before the first record.
 * <p>
 * A record whose listener fails is tried {@code app.kafka.retry.attempts} times in all, with an exponential pause
 * between attempts, and then answered by {@link FailedRecordAnswerer}. Without this, Spring Kafka retries ten times
 * back to back (each attempt of a chat request runs the model again) and then skips the record without an answer.
 * The pause is spent in the consumer thread, so {@link KafkaPollBudget} counts it.
 */
@Configuration
public class KafkaConfig {

    @Bean
    DefaultErrorHandler kafkaErrorHandler(FailedRecordAnswerer answerer,
                                          @Value("${app.kafka.retry.attempts:4}") int attempts,
                                          @Value("${app.kafka.retry.initial-backoff:2s}") Duration initialBackoff,
                                          @Value("${app.kafka.retry.max-backoff:10s}") Duration maxBackoff) {
        if (attempts < 1) {
            throw new IllegalArgumentException("app.kafka.retry.attempts must be at least 1");
        }
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(attempts - 1);
        backOff.setInitialInterval(initialBackoff.toMillis());
        backOff.setMultiplier(2);
        backOff.setMaxInterval(maxBackoff.toMillis());
        return new DefaultErrorHandler(answerer, backOff);
    }

    @Bean
    public NewTopic aiRequestsTopic() {
        return TopicBuilder.name(KafkaTopics.AI_REQUESTS).partitions(1).replicas(1).build();
    }

    @Bean
    public NewTopic aiResponsesTopic() {
        return TopicBuilder.name(KafkaTopics.AI_RESPONSES).partitions(1).replicas(1).build();
    }

    @Bean
    public NewTopic aiToolCallsTopic() {
        return TopicBuilder.name(KafkaTopics.AI_TOOL_CALLS).partitions(1).replicas(1).build();
    }

    @Bean
    public NewTopic aiToolResultsTopic() {
        return TopicBuilder.name(KafkaTopics.AI_TOOL_RESULTS).partitions(1).replicas(1).build();
    }

    @Bean
    public NewTopic aiToolAuditTopic() {
        return TopicBuilder.name(KafkaTopics.AI_TOOL_AUDIT).partitions(1).replicas(1).build();
    }
}
