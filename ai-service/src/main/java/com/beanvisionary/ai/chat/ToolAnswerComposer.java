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
 *   model, and it fails closed: only an explicit boolean {@code match=false} clears the transaction.</li>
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
        if (SANCTIONS_TOOL.equals(result.tool()) && result.status() != ToolResultEvent.Status.SUCCESS) {
            return SANCTIONS_NOT_COMPLETED.formatted(result.args().get("name"), result.error());
        }
        return switch (result.status()) {
            case REJECTED -> "The request needed the tool '%s', but it was not executed: %s"
                    .formatted(result.tool(), result.error());
            case ERROR -> "The tool '%s' failed: %s".formatted(result.tool(), result.error());
            case SUCCESS -> SANCTIONS_TOOL.equals(result.tool())
                    ? sanctionsVerdict(result)
                    : summarise(result);
        };
    }

    /**
     * The answer without the second model pass, for when the normal path failed: sanctions and failed calls use their
     * templates as usual, and other successful results are shown as data.
     */
    public String composeWithoutModel(ToolResultEvent result) {
        if (result.status() == ToolResultEvent.Status.SUCCESS && !SANCTIONS_TOOL.equals(result.tool())) {
            return asData(result);
        }
        return compose(result);
    }

    static final String SANCTIONS_NOT_COMPLETED = "**SANCTIONS CHECK NOT COMPLETED** for '%s': %s. "
            + "Do not proceed with the transaction until the screening succeeds or the compliance team reviews it.";

    static final String SANCTIONS_INCONCLUSIVE = "**SANCTIONS CHECK INCONCLUSIVE** for '%s': the screening result "
            + "could not be interpreted. Do not proceed with the transaction until the compliance team reviews it.";

    /** Only {@code match} as the boolean {@code false} clears a transaction; anything else is inconclusive. */
    static String sanctionsVerdict(ToolResultEvent result) {
        Map<String, Object> r = result.result();
        Object name = r.getOrDefault("name", result.args().get("name"));
        Object match = r.get("match");
        if (Boolean.TRUE.equals(match)) {
            double score = r.get("score") instanceof Number n ? n.doubleValue() : 0;
            return ("**SANCTIONS MATCH FOUND** for '%s' (rule: %s, confidence: %.0f%%). "
                    + "The transaction must be blocked and the compliance team notified.")
                    .formatted(name, r.get("rule"), score * 100);
        }
        if (Boolean.FALSE.equals(match)) {
            return "**NO SANCTIONS MATCH** for '%s' (rule: %s). The transaction may proceed."
                    .formatted(name, r.get("rule"));
        }
        log.warn("Inconclusive sanctions result for request {}: match={}", result.requestId(), match);
        return SANCTIONS_INCONCLUSIVE.formatted(name);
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
        return asData(result);
    }

    private String asData(ToolResultEvent result) {
        return "Result of %s: %s".formatted(result.tool(), jsonMapper.writeValueAsString(result.result()));
    }
}
