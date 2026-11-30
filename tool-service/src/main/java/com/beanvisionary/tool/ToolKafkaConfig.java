package com.beanvisionary.tool;

import tools.jackson.databind.json.JsonMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.support.converter.RecordMessageConverter;
import org.springframework.kafka.support.converter.StringJacksonJsonMessageConverter;

@Configuration
public class ToolKafkaConfig {

    @Bean
    RecordMessageConverter recordMessageConverter(JsonMapper mapper) {
        return new StringJacksonJsonMessageConverter(mapper);
    }
}
