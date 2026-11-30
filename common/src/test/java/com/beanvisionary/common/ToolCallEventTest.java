package com.beanvisionary.common;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ToolCallEventTest {

    @Test
    void nullArgumentValuesAreKeptAndTheMapIsImmutable() {
        Map<String, Object> args = new HashMap<>();
        args.put("budget", 250);
        args.put("channel", null);

        ToolCallEvent event = new ToolCallEvent("r-1", "u-1", "s-1", "q", "launchCampaign", args, List.of(), Instant.now());
        args.put("budget", 999_999);

        assertThat(event.args()).containsEntry("budget", 250).containsEntry("channel", null);
        assertThatThrownBy(() -> event.args().put("x", 1)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void missingCollectionsBecomeEmpty() {
        ToolCallEvent event = new ToolCallEvent("r-1", null, null, null, "lookupOrder", null, null, Instant.now());

        assertThat(event.args()).isEmpty();
        assertThat(event.sources()).isEmpty();
    }
}
