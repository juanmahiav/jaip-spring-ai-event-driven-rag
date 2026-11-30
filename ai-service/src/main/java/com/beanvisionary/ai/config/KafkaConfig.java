package com.beanvisionary.ai.config;

import com.beanvisionary.common.KafkaTopics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** Topics are declared here so they exist with the expected settings before the first record. */
@Configuration
public class KafkaConfig {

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
