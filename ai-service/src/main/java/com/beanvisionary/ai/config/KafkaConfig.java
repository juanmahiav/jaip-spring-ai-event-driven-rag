package com.beanvisionary.ai.config;

import com.beanvisionary.common.KafkaTopics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.support.converter.JacksonJsonMessageConverter;
import org.springframework.kafka.support.converter.RecordMessageConverter;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class KafkaConfig {

    /** Converts JSON record values to the type declared by each {@code @KafkaListener} method. */
    @Bean
    public RecordMessageConverter recordMessageConverter(JsonMapper jsonMapper) {
        return new JacksonJsonMessageConverter(jsonMapper);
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
}
