package com.beanvisionary.tool;

import com.beanvisionary.common.KafkaTopics;
import com.beanvisionary.common.ToolAuditEvent;
import com.beanvisionary.common.ToolCallEvent;
import com.beanvisionary.common.ToolResultEvent;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * tool-service against a real Kafka broker: consumes ai.tool.calls.v2 and publishes results and audit records with
 * the shared JSON contract. The MCP server is mocked at the gateway boundary.
 */
@Testcontainers
@SpringBootTest(properties = {
        "spring.ai.mcp.client.enabled=false",
        "app.tools.allowed=lookupOrder"
})
class ToolServiceIntegrationTest {

    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.4.0");

    @MockitoBean
    McpToolGateway gateway;

    @Autowired
    KafkaTemplate<String, Object> kafkaTemplate;

    @Test
    void executesAllowedToolsAndAuditsTheCall() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(new McpToolGateway.DiscoveredTool(
                Schemas.tool("lookupOrder", Schemas.LOOKUP_ORDER), mock(McpSyncClient.class))));
        when(gateway.call(any(), anyMap(), anyString())).thenReturn(McpSchema.CallToolResult.builder()
                .addTextContent("{\"orderId\":\"A1234\",\"found\":true}").isError(false).build());
        String requestId = publish("lookupOrder", Map.of("orderId", "A1234"));

        ToolResultEvent result = awaitRecord(KafkaTopics.AI_TOOL_RESULTS, ToolResultEvent.class, requestId);
        ToolAuditEvent audit = awaitRecord(KafkaTopics.AI_TOOL_AUDIT, ToolAuditEvent.class, requestId);

        assertThat(result.status()).isEqualTo(ToolResultEvent.Status.SUCCESS);
        assertThat(result.result()).containsEntry("found", true);
        assertThat(audit.decision()).isEqualTo(ToolPolicy.ALLOWED);
        assertThat(audit.sessionId()).isEqualTo("s-it");
        assertThat(audit.arguments()).containsEntry("orderId", "A1234");
        assertThat(audit.result()).containsEntry("orderId", "A1234");
        assertThat(audit.traceId()).isNotBlank();
        assertThat(audit.timestamp()).isNotNull();
    }

    @Test
    void aRedeliveredCallIsNotExecutedTwice() {
        when(gateway.find("lookupOrder")).thenReturn(Optional.of(new McpToolGateway.DiscoveredTool(
                Schemas.tool("lookupOrder", Schemas.LOOKUP_ORDER), mock(McpSyncClient.class))));
        when(gateway.call(any(), anyMap(), anyString())).thenReturn(McpSchema.CallToolResult.builder()
                .addTextContent("{\"orderId\":\"B7788\",\"found\":true}").isError(false).build());
        String requestId = publish("lookupOrder", Map.of("orderId", "B7788"));
        awaitRecord(KafkaTopics.AI_TOOL_RESULTS, ToolResultEvent.class, requestId);
        kafkaTemplate.send(KafkaTopics.AI_TOOL_CALLS, requestId, new ToolCallEvent(requestId, "u-it", "s-it",
                "question", "lookupOrder", Map.of("orderId", "B7788"), List.of(), Instant.now()));

        List<Object> audits = awaitRecords(KafkaTopics.AI_TOOL_AUDIT, requestId, 2);

        assertThat(audits).extracting(a -> ((ToolAuditEvent) a).decision())
                .containsExactly(ToolPolicy.ALLOWED, ToolPolicy.DUPLICATE);
        verify(gateway, times(1)).call(any(), anyMap(), anyString());
    }

    @Test
    void rejectsToolsOutsideTheAllowlist() {
        when(gateway.find(anyString())).thenReturn(Optional.of(new McpToolGateway.DiscoveredTool(
                Schemas.tool("launchCampaign", Schemas.LAUNCH_CAMPAIGN), mock(McpSyncClient.class))));
        String requestId = publish("launchCampaign", Map.of("budget", 500));

        ToolResultEvent result = awaitRecord(KafkaTopics.AI_TOOL_RESULTS, ToolResultEvent.class, requestId);
        ToolAuditEvent audit = awaitRecord(KafkaTopics.AI_TOOL_AUDIT, ToolAuditEvent.class, requestId);

        assertThat(result.status()).isEqualTo(ToolResultEvent.Status.REJECTED);
        assertThat(result.error()).contains("allowlist");
        assertThat(audit.decision()).isEqualTo(ToolPolicy.NOT_ALLOWLISTED);
    }

    private String publish(String tool, Map<String, Object> args) {
        String requestId = UUID.randomUUID().toString();
        kafkaTemplate.send(KafkaTopics.AI_TOOL_CALLS, requestId, new ToolCallEvent(requestId, "u-it", "s-it",
                "question", tool, args, List.of(), Instant.now()));
        return requestId;
    }

    private List<Object> awaitRecords(String topic, String key, int count) {
        List<Object> found = new ArrayList<>();
        try (Consumer<String, Object> consumer = consumer()) {
            consumer.subscribe(List.of(topic));
            Instant deadline = Instant.now().plusSeconds(30);
            while (Instant.now().isBefore(deadline) && found.size() < count) {
                for (ConsumerRecord<String, Object> record : consumer.poll(Duration.ofMillis(250))) {
                    if (key.equals(record.key())) {
                        found.add(record.value());
                    }
                }
            }
        }
        return found;
    }

    private Consumer<String, Object> consumer() {
        return new DefaultKafkaConsumerFactory<String, Object>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "probe-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, JacksonJsonDeserializer.class,
                JacksonJsonDeserializer.TRUSTED_PACKAGES, "com.beanvisionary.common",
                JacksonJsonDeserializer.TYPE_MAPPINGS, "toolresult:com.beanvisionary.common.ToolResultEvent,"
                        + "toolaudit:com.beanvisionary.common.ToolAuditEvent,toolcall:com.beanvisionary.common.ToolCallEvent"))
                .createConsumer();
    }

    private <T> T awaitRecord(String topic, Class<T> type, String key) {
        Map<String, Object> props = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "probe-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, JacksonJsonDeserializer.class,
                JacksonJsonDeserializer.TRUSTED_PACKAGES, "com.beanvisionary.common",
                JacksonJsonDeserializer.TYPE_MAPPINGS, "toolresult:com.beanvisionary.common.ToolResultEvent,"
                        + "toolaudit:com.beanvisionary.common.ToolAuditEvent,toolcall:com.beanvisionary.common.ToolCallEvent");
        try (Consumer<String, Object> consumer = new DefaultKafkaConsumerFactory<String, Object>(props).createConsumer()) {
            consumer.subscribe(List.of(topic));
            List<Object> seen = new ArrayList<>();
            Instant deadline = Instant.now().plusSeconds(30);
            while (Instant.now().isBefore(deadline)) {
                for (ConsumerRecord<String, Object> record : consumer.poll(Duration.ofMillis(250))) {
                    seen.add(record.value());
                    if (key.equals(record.key()) && type.isInstance(record.value())) {
                        return type.cast(record.value());
                    }
                }
            }
            throw new AssertionError("No " + type.getSimpleName() + " for " + key + " on " + topic + "; seen " + seen);
        }
    }
}
