package com.beanvisionary.common;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChatResponseTest {

    @Test
    void theKindIsExplicitSoAnAnswerMayStartWithThePartialPrefix() {
        ChatResponse answer = ChatResponse.finalAnswer("r-1", "u", "s", "[partial] results are shown below", List.of(),
                List.of());

        assertThat(answer.effectiveKind()).isEqualTo(ChatResponse.Kind.FINAL);
        assertThat(ChatResponse.partial("r-1", "u", "s", "Refunds ").effectiveKind())
                .isEqualTo(ChatResponse.Kind.PARTIAL);
        assertThat(ChatResponse.rejected("r-1", "u", "s", "reused id").effectiveKind())
                .isEqualTo(ChatResponse.Kind.REJECTED);
    }

    @Test
    void anEventWithoutKindIsClassifiedByThePrefix() {
        // Published before the kind field existed.
        assertThat(legacy("[partial]Refunds ").effectiveKind()).isEqualTo(ChatResponse.Kind.PARTIAL);
        assertThat(legacy("Refunds are possible within 30 days.").effectiveKind()).isEqualTo(ChatResponse.Kind.FINAL);
        assertThat(legacy(null).effectiveKind()).isEqualTo(ChatResponse.Kind.FINAL);
    }

    private static ChatResponse legacy(String answer) {
        return new ChatResponse("r-1", "u", "s", answer, List.of(), List.of(), Instant.now(), null);
    }
}
