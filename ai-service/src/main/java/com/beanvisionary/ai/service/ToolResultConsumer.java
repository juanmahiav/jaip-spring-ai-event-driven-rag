package com.beanvisionary.ai.service;

import com.beanvisionary.common.ChatResponse;
import com.beanvisionary.common.ToolCall;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static com.beanvisionary.common.KafkaTopics.AI_RESPONSES;
import static com.beanvisionary.common.KafkaTopics.AI_TOOL_RESULTS;

@Component
public class ToolResultConsumer {
    private static final Logger logger = LoggerFactory.getLogger(ToolResultConsumer.class);
    
    private static final String SANCTIONS_MATCH_TEMPLATE = 
            "**SANCTIONS MATCH FOUND**: Customer is on the sanctions list (Rule: %s, Confidence: %.0f%%). " +
            "Transaction must be blocked and compliance team notified immediately.";
    
    private static final String SANCTIONS_NO_MATCH_TEMPLATE = 
            "**NO SANCTIONS MATCH**: Customer is not on any sanctions list (Rule: %s, Confidence: %.0f%%). " +
            "Transaction may proceed.";
    
    private final long cleanupIntervalMs;
    private final long expirationTimeMs;
    private final ChatClient chat;
    private final KafkaTemplate<String, ChatResponse> producer;
    
    private final Map<String, ProcessedRequestEntry> processedRequests = new ConcurrentHashMap<>();
    
    private final Map<String, RequestContextEntry> requestContext = new ConcurrentHashMap<>();

    public ToolResultConsumer(
            ChatClient chat, 
            KafkaTemplate<String, ChatResponse> producer,
            @Value("${app.cleanup.interval-ms:300000}") long cleanupIntervalMs,
            @Value("${app.cleanup.expiration-time-ms:3600000}") long expirationTimeMs) {
        this.chat = chat;
        this.producer = producer;
        this.cleanupIntervalMs = cleanupIntervalMs;
        this.expirationTimeMs = expirationTimeMs;
    }
    
    private record ProcessedRequestEntry(Map<String, Object> result, long timestamp) {}
    private record RequestContextEntry(String userId, String sessionId, long timestamp) {}
    
    public void storeRequestContext(String requestId, String userId, String sessionId) {
        requestContext.put(requestId, new RequestContextEntry(userId, sessionId, System.currentTimeMillis()));
        logger.info("Stored context for request {}: userId={}, sessionId={}", requestId, userId, sessionId);
    }

    @Scheduled(fixedRateString = "${app.cleanup.interval-ms:300000}")
    public void cleanupExpiredEntries() {
        long currentTime = System.currentTimeMillis();
        long expirationThreshold = currentTime - expirationTimeMs;
        
        boolean processedRemoved = processedRequests.entrySet().removeIf(entry -> 
            entry.getValue().timestamp() < expirationThreshold);
        
        boolean contextRemoved = requestContext.entrySet().removeIf(entry -> 
            entry.getValue().timestamp() < expirationThreshold);
        
        if (processedRemoved || contextRemoved) {
            logger.info("Cleanup completed: removed expired entries from maps (processedRequests: {}, requestContext: {})", 
                       processedRemoved ? "yes" : "no", contextRemoved ? "yes" : "no");
        }
    }

    @KafkaListener(topics = AI_TOOL_RESULTS, groupId = "ai-service")
    public void handle(Map<String, Object> msg) {
        logger.info("Received tool result: {}", msg);
        
        try {
            if (msg == null) {
                logger.warn("Received null message");
                return;
            }
            
            String requestId = (String) msg.get("requestId");
            String toolName  = (String) msg.get("tool");
            Map<String, Object> args = (Map<String, Object>) msg.get("args");
            Map<String, Object> result = (Map<String, Object>) msg.get("result");
            
            if (requestId == null) {
                logger.warn("Received message with null requestId: {}", msg);
                return;
            }
            
            if (shouldProcessResult(requestId, result)) {
                logger.info("Processing tool result for request {} with tool {}", requestId, toolName);
                
                String resultJson = "null";
                try {
                    resultJson = tools.jackson.databind.json.JsonMapper.builder().build()
                            .valueToTree(result).toPrettyString();
                } catch (Exception e) {
                    logger.warn("Could not format result as JSON: {}", e.getMessage());
                }

                logger.info("Formatted tool result: {}", resultJson);

                String finalAnswer = generateDeterministicResponse(toolName, result);

                logger.info("Generated final answer for request {}: {}", requestId, finalAnswer);

                RequestContextEntry contextEntry = requestContext.get(requestId);
                String userId = contextEntry != null ? contextEntry.userId() : "user-1";
                String sessionId = contextEntry != null ? contextEntry.sessionId() : "session-1";
                
                if (userId == null) userId = "user-1";
                if (sessionId == null) sessionId = "session-1";
                
                logger.info("Using context for response: userId={}, sessionId={}", userId, sessionId);

                ChatResponse response = new ChatResponse(requestId, userId, sessionId,
                        finalAnswer, List.of(new ToolCall(toolName, args != null ? args : Map.of())), List.of(), Instant.now());
                
                producer.send(AI_RESPONSES, response);
                logger.info("Sent final response to Kafka for request {}", requestId);
                
                requestContext.remove(requestId);
                
                processedRequests.put(requestId, new ProcessedRequestEntry(result, System.currentTimeMillis()));
            } else {
                logger.info("Skipping tool result for request {} (already have better result)", requestId);
            }
            
        } catch (Exception e) {
            logger.error("Error processing tool result: {}", e.getMessage(), e);
        }
    }
    
    private boolean shouldProcessResult(String requestId, Map<String, Object> newResult) {
        ProcessedRequestEntry existingEntry = processedRequests.get(requestId);
        
        if (existingEntry == null) {
            return true;
        }
        
        Map<String, Object> existingResult = existingEntry.result();
        double existingScore = getScore(existingResult);
        double newScore = getScore(newResult);
        
        boolean shouldProcess = newScore > existingScore;
        logger.info("Comparing results for {}: existing score {} vs new score {} -> {}", 
            requestId, existingScore, newScore, shouldProcess ? "PROCESS" : "SKIP");
            
        return shouldProcess;
    }
    
    private double getScore(Map<String, Object> result) {
        Object score = result.get("score");
        if (score instanceof Number) {
            return ((Number) score).doubleValue();
        }
        return 0.0;
    }
    
    private String generateDeterministicResponse(String toolName, Map<String, Object> result) {
        if (result == null) {
            return String.format("Tool %s executed but returned no result", toolName != null ? toolName : "unknown");
        }
        
        switch (toolName != null ? toolName : "") {
            case "checkSanctionsList":
                Boolean match = (Boolean) result.get("match");
                String rule = (String) result.get("rule");
                Object scoreObj = result.get("score");
                double score = scoreObj instanceof Number ? ((Number) scoreObj).doubleValue() : 0.0;
                
                if (match != null && match) {
                    return String.format(SANCTIONS_MATCH_TEMPLATE, 
                                       rule != null ? rule : "unknown", 
                                       score * 100);
                } else {
                    return String.format(SANCTIONS_NO_MATCH_TEMPLATE, 
                                       rule != null ? rule : "unknown", 
                                       score * 100);
                }
                
            case "lookupOrder":
                return String.format("Order lookup completed: %s", result.toString());
                
            case "launchCampaign":
                return String.format("Campaign launch completed: %s", result.toString());
                
            default:
                return String.format("Tool %s executed successfully: %s", toolName != null ? toolName : "unknown", result.toString());
        }
    }
}