package com.beanvisionary.tool;

import com.beanvisionary.common.PollBudget;
import io.modelcontextprotocol.client.McpSyncClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Fails startup if the slowest tool call does not fit Kafka's poll interval ({@link PollBudget}).
 * <p>
 * A tool call may refresh the catalog of every MCP server ({@code initialize} and up to {@code app.mcp.max-tool-pages}
 * pages of {@code tools/list}, {@code spring.ai.mcp.client.request-timeout} each), call the tool up to
 * {@code app.tools.call-attempts} times with {@code app.tools.call-retry-backoff} between attempts, send the audit
 * record ({@code max.block.ms}) and publish the result ({@code max.block.ms} plus {@code app.kafka.publish-timeout}).
 * The Kafka settings are the effective ones, raw {@code properties} overrides included.
 */
@Configuration
class KafkaPollBudget {

    @Autowired
    KafkaPollBudget(KafkaProperties kafka, ObjectProvider<McpSyncClient> clients,
                    @Value("${app.mcp.max-tool-pages:3}") int maxToolPages,
                    @Value("${spring.ai.mcp.client.request-timeout:20s}") Duration mcpTimeout,
                    @Value("${app.kafka.publish-timeout:10s}") Duration publishTimeout,
                    @Value("${app.tools.call-attempts:3}") int callAttempts,
                    @Value("${app.tools.call-retry-backoff:1s}") Duration retryBackoff) {
        this(kafka, clients.stream().count(), maxToolPages, mcpTimeout, publishTimeout, callAttempts, retryBackoff);
    }

    KafkaPollBudget(KafkaProperties kafka, long mcpServers, int maxToolPages, Duration mcpTimeout,
                    Duration publishTimeout, int callAttempts, Duration retryBackoff) {
        Duration maxBlock = PollBudget.maxBlock(kafka.buildProducerProperties());
        Duration discovery = mcpTimeout.multipliedBy(Math.max(1, mcpServers) * (1L + maxToolPages));
        Duration calls = mcpTimeout.multipliedBy(callAttempts).plus(retryBackoff.multipliedBy(callAttempts - 1L));
        Duration toolCall = discovery.plus(calls).plus(maxBlock).plus(maxBlock).plus(publishTimeout);
        PollBudget.requireWithin("tool-service", kafka.buildConsumerProperties(), toolCall);
    }
}
