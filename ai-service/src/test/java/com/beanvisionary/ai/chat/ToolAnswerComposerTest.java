package com.beanvisionary.ai.chat;

import com.beanvisionary.common.ToolResultEvent;
import com.beanvisionary.common.ToolResultEvent.Status;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class ToolAnswerComposerTest {

    private final ChatClient chatClient = mock(ChatClient.class);
    private final ToolAnswerComposer composer = new ToolAnswerComposer(chatClient, JsonMapper.builder().build());

    private static ToolResultEvent result(String tool, Status status, Map<String, Object> result, String error) {
        return new ToolResultEvent("r-1", "u-1", "s-1", "question", tool, Map.of("name", "John Danger"),
                status, result, error, 12, List.of(), Instant.now());
    }

    @Test
    void sanctionsMatchesUseTheDeterministicTemplateWithoutCallingTheModel() {
        String answer = composer.compose(result("checkSanctionsList", Status.SUCCESS,
                Map.of("name", "John Danger", "match", true, "score", 1.0, "rule", "exact"), null));

        assertThat(answer).startsWith("**SANCTIONS MATCH FOUND** for 'John Danger'")
                .contains("rule: exact").contains("confidence: 100%");
        verifyNoInteractions(chatClient);
    }

    @Test
    void sanctionsNoHitIsReportedDeterministically() {
        String answer = composer.compose(result("checkSanctionsList", Status.SUCCESS,
                Map.of("name", "Mary Smith", "match", false, "score", 0.0, "rule", "no-hit"), null));

        assertThat(answer).startsWith("**NO SANCTIONS MATCH** for 'Mary Smith'");
        verifyNoInteractions(chatClient);
    }

    @Test
    void sanctionsResultsWithoutAnExplicitBooleanAreInconclusive() {
        for (Map<String, Object> result : List.<Map<String, Object>>of(
                Map.of("text", "Screening service returned plain text"),
                Map.of("name", "John Danger", "match", "true", "rule", "exact"),
                Map.of("name", "John Danger", "match", "false", "rule", "exact"))) {
            String answer = composer.compose(result("checkSanctionsList", Status.SUCCESS, result, null));

            assertThat(answer).startsWith("**SANCTIONS CHECK INCONCLUSIVE**").contains("Do not proceed")
                    .doesNotContain("may proceed");
        }
        verifyNoInteractions(chatClient);
    }

    @Test
    void failedOrRejectedSanctionsChecksDoNotClearTheTransaction() {
        assertThat(composer.compose(result("checkSanctionsList", Status.ERROR, null, "the tool server is unavailable")))
                .startsWith("**SANCTIONS CHECK NOT COMPLETED** for 'John Danger'").contains("Do not proceed");
        assertThat(composer.compose(result("checkSanctionsList", Status.REJECTED, null, "not in the allowlist")))
                .startsWith("**SANCTIONS CHECK NOT COMPLETED**");
    }

    @Test
    void rejectedAndFailedCallsAreExplained() {
        assertThat(composer.compose(result("launchCampaign", Status.REJECTED, null, "not allowed")))
                .contains("was not executed: not allowed");
        assertThat(composer.compose(result("lookupOrder", Status.ERROR, null, "timeout")))
                .contains("failed: timeout");
        verifyNoInteractions(chatClient);
    }

    @Test
    void withoutTheModelOtherResultsAreShownAsDataAndSanctionsKeepTheirTemplate() {
        assertThat(composer.composeWithoutModel(result("lookupOrder", Status.SUCCESS,
                Map.of("orderId", "A1234", "found", true), null)))
                .startsWith("Result of lookupOrder: ").contains("\"orderId\":\"A1234\"");
        assertThat(composer.composeWithoutModel(result("checkSanctionsList", Status.SUCCESS,
                Map.of("name", "John Danger", "match", true, "score", 1.0, "rule", "exact"), null)))
                .startsWith("**SANCTIONS MATCH FOUND** for 'John Danger'");
        verifyNoInteractions(chatClient);
    }
}
