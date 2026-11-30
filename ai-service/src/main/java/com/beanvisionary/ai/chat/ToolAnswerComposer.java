package com.beanvisionary.ai.chat;

import com.beanvisionary.common.PromptTemplates;
import com.beanvisionary.common.ToolResultEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

/**
 * Turns a tool result into the final answer.
 * <ul>
 *   <li>Sanctions screening is rendered from a fixed template: a compliance verdict is never paraphrased by the
 *   model.</li>
 *   <li>Other successful results are summarised by the model (second pass, no tools available).</li>
 *   <li>Rejected or failed calls produce a plain explanation.</li>
 * </ul>
 */
@Component
public class ToolAnswerComposer {

    static final String SANCTIONS_TOOL = "checkSanctionsList";

    private static final Logger log = LoggerFactory.getLogger(ToolAnswerComposer.class);

    private final ChatClient chatClient;
    private final JsonMapper jsonMapper;

    public ToolAnswerComposer(ChatClient chatClient, JsonMapper jsonMapper) {
        this.chatClient = chatClient;
        this.jsonMapper = jsonMapper;
    }

    public String compose(ToolResultEvent result) {
        return switch (result.status()) {
            case REJECTED -> "The request needed the tool '%s', but it was not executed: %s"
                    .formatted(result.tool(), result.error());
            case ERROR -> "The tool '%s' failed: %s".formatted(result.tool(), result.error());
            case SUCCESS -> SANCTIONS_TOOL.equals(result.tool())
                    ? sanctionsVerdict(result)
                    : summarise(result);
        };
    }

    static String sanctionsVerdict(ToolResultEvent result) {
        Map<String, Object> r = result.result();
        Object name = r.getOrDefault("name", result.args().get("name"));
        if (Boolean.TRUE.equals(r.get("match"))) {
            double score = r.get("score") instanceof Number n ? n.doubleValue() : 0;
            return ("**SANCTIONS MATCH FOUND** for '%s' (rule: %s, confidence: %.0f%%). "
                    + "The transaction must be blocked and the compliance team notified.")
                    .formatted(name, r.get("rule"), score * 100);
        }
        return "**NO SANCTIONS MATCH** for '%s' (rule: %s). The transaction may proceed."
                .formatted(name, r.get("rule"));
    }

    private String summarise(ToolResultEvent result) {
        String resultJson = jsonMapper.writeValueAsString(result.result());
        try {
            String answer = chatClient.prompt()
                    .system(PromptTemplates.TOOL_ANSWER_SYSTEM)
                    .user(PromptTemplates.TOOL_ANSWER_USER.formatted(result.query(), result.tool(),
                            jsonMapper.writeValueAsString(result.args()), resultJson))
                    .call()
                    .content();
            if (answer != null && !answer.isBlank()) {
                return answer.trim();
            }
        } catch (RuntimeException e) {
            log.warn("Could not summarise tool result for request {}: {}", result.requestId(), e.toString());
        }
        return "Result of %s: %s".formatted(result.tool(), resultJson);
    }
}
