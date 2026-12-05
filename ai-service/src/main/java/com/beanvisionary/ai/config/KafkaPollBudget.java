package com.beanvisionary.ai.config;

import com.beanvisionary.common.PollBudget;
import io.modelcontextprotocol.client.McpSyncClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Fails startup if the slowest record does not fit Kafka's poll interval ({@link PollBudget}).
 * <p>
 * A chat request embeds the query (one Ollama call, {@code spring.http.clients.read-timeout}), discovers the tools of
 * every MCP server ({@code initialize} and up to {@code app.mcp.max-tool-pages} pages of {@code tools/list}, each
 * bounded by {@code spring.ai.mcp.client.request-timeout}), streams the model answer ({@code app.chat.timeout}),
 * flushes the last chunk and publishes the final answer or tool call ({@code max.block.ms} each, plus
 * {@code app.kafka.publish-timeout}). A tool result needs one model call and the final answer. After a failed
 * attempt the same poll also holds the retry pause ({@code app.kafka.retry.max-backoff}) or, after the last attempt,
 * the failure answer (one more publication). The Qdrant search has no timeout of its own and is not counted. The Kafka
 * settings are the effective ones, raw {@code properties} overrides included.
 */
@Configuration
class KafkaPollBudget {

    @Autowired
    KafkaPollBudget(KafkaProperties kafka, ObjectProvider<McpSyncClient> clients,
                    @Value("${app.mcp.max-tool-pages:3}") int maxToolPages,
                    @Value("${spring.http.clients.read-timeout:#{null}}") Duration readTimeout,
                    @Value("${spring.ai.mcp.client.request-timeout:20s}") Duration mcpTimeout,
                    @Value("${app.chat.timeout:5m}") Duration chatTimeout,
                    @Value("${app.kafka.publish-timeout:10s}") Duration publishTimeout,
                    @Value("${app.kafka.retry.max-backoff:10s}") Duration maxBackoff) {
        this(kafka, clients.stream().count(), maxToolPages, readTimeout, mcpTimeout, chatTimeout, publishTimeout,
                maxBackoff);
    }

    KafkaPollBudget(KafkaProperties kafka, long mcpServers, int maxToolPages, Duration readTimeout, Duration mcpTimeout,
                    Duration chatTimeout, Duration publishTimeout, Duration maxBackoff) {
        if (readTimeout == null) {
            throw new IllegalStateException("spring.http.clients.read-timeout must be set: without it a model call has "
                    + "no time limit and a chat request can outlast the Kafka poll interval");
        }
        Duration maxBlock = PollBudget.maxBlock(kafka.buildProducerProperties());
        Duration publish = maxBlock.plus(publishTimeout);
        Duration discovery = mcpTimeout.multipliedBy(Math.max(1, mcpServers) * (1L + maxToolPages));
        Duration chatRequest = readTimeout.plus(discovery).plus(chatTimeout).plus(maxBlock).plus(publish);
        Duration toolResult = readTimeout.plus(publish);
        Duration afterFailure = maxBackoff.compareTo(publish) >= 0 ? maxBackoff : publish;
        Duration slowest = (chatRequest.compareTo(toolResult) >= 0 ? chatRequest : toolResult).plus(afterFailure);
        PollBudget.requireWithin("ai-service", kafka.buildConsumerProperties(), slowest);
    }
}
