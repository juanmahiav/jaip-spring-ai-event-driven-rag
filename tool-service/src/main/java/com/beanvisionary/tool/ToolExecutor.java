package com.beanvisionary.tool;

import com.beanvisionary.common.ToolCallEvent;
import com.beanvisionary.common.ToolResultEvent;
import com.beanvisionary.common.ToolResultEvent.Status;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Executes a {@link ToolCallEvent}: idempotency check, discovery check, policy check (allowlist and schema), MCP
 * call, audit record.
 * <p>
 * A call that gets no answer (connection refused, timeout, a server restart that dropped the MCP session) is repeated
 * up to {@code app.tools.call-attempts} times with the same idempotency key, but only for a tool that is safe to
 * repeat: read-only or idempotent according to its MCP annotations, or listed in
 * {@code app.tools.idempotency-key-tools} because the server runs it once per key. If it still gets no answer, the
 * failure is not recorded in the ledger, so a redelivery tries again instead of replaying the outage. A tool that is
 * not safe to repeat is called once, and its failure is recorded because the call may have run.
 * <p>
 * Only the MCP call is repeated. The outcome is recorded in the ledger before the audit record is sent, so an audit
 * failure (which fails the listener) leads to a redelivery that replays the real outcome.
 */
@Service
public class ToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(ToolExecutor.class);

    private final McpToolGateway gateway;
    private final ToolPolicy policy;
    private final ToolAuditLog audit;
    private final ExecutionLedger ledger;
    private final JsonMapper jsonMapper;
    private final int callAttempts;
    private final Duration retryBackoff;
    private final Set<String> idempotencyKeyTools;

    public ToolExecutor(McpToolGateway gateway, ToolPolicy policy, ToolAuditLog audit, ExecutionLedger ledger,
                        JsonMapper jsonMapper,
                        @Value("${app.tools.call-attempts:3}") int callAttempts,
                        @Value("${app.tools.call-retry-backoff:1s}") Duration retryBackoff,
                        @Value("${app.tools.idempotency-key-tools:}") List<String> idempotencyKeyTools) {
        if (callAttempts < 1) {
            throw new IllegalArgumentException("app.tools.call-attempts must be at least 1");
        }
        this.gateway = gateway;
        this.policy = policy;
        this.audit = audit;
        this.ledger = ledger;
        this.jsonMapper = jsonMapper;
        this.callAttempts = callAttempts;
        this.retryBackoff = retryBackoff;
        this.idempotencyKeyTools = idempotencyKeyTools.stream().map(String::trim).filter(n -> !n.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    public ToolResultEvent execute(ToolCallEvent call) {
        Optional<ToolResultEvent> previous = ledger.find(call);
        if (previous.isPresent()) {
            if (!sameArguments(previous.get().args(), call.args())) {
                // Replaying the recorded result would pair these arguments with the outcome of others (e.g. the
                // campaign launched with another budget); running the tool would act twice for one request.
                log.warn("Tool {} already ran for request {} with other arguments; rejected", call.tool(),
                        call.requestId());
                return audited(call, ToolPolicy.ARGUMENT_CONFLICT, ToolResultEvent.of(call, Status.REJECTED, null,
                        "this request already ran " + call.tool() + " with other arguments "
                                + ToolPolicy.withoutNulls(previous.get().args()), 0));
            }
            log.info("Tool {} already executed for request {}; replaying its result", call.tool(), call.requestId());
            return audited(call, ToolPolicy.DUPLICATE, previous.get());
        }
        Optional<McpToolGateway.DiscoveredTool> tool;
        try {
            tool = gateway.find(call.tool());
        } catch (McpUnavailableException e) {
            // Not executed and not a policy rejection: report the outage as such.
            return audited(call, ToolPolicy.TOOL_SERVER_UNAVAILABLE,
                    ToolResultEvent.of(call, Status.ERROR, null, "the tool server is unavailable", 0));
        }
        if (tool.isEmpty()) {
            return audited(call, ToolPolicy.UNKNOWN_TOOL, ToolResultEvent.of(call, Status.REJECTED, null,
                    "tool '" + call.tool() + "' is not published by any MCP server", 0));
        }
        // The policy sees the arguments as proposed (an undeclared name is rejected even with a null value); the
        // server gets them without nulls, which the policy treats as omitted optional arguments.
        ToolPolicy.Decision decision = policy.evaluate(tool.get().tool(), call.args());
        if (!decision.isAllowed()) {
            return audited(call, decision.code(), ToolResultEvent.of(call, Status.REJECTED, null, decision.reason(), 0));
        }
        Map<String, Object> args = ToolPolicy.withoutNulls(call.args());
        McpSchema.Tool definition = tool.get().tool();
        boolean repeatable = repeatable(definition);
        int attempts = repeatable ? callAttempts : 1;
        String key = ExecutionLedger.idempotencyKey(call);
        long start = System.nanoTime();
        McpSchema.CallToolResult response = null;
        RuntimeException failure = null;
        int attempt = 0;
        // Only the MCP call is repeated: recording and auditing the outcome happen once, after the loop, so a failure
        // there can neither trigger another call nor replace the outcome of the call.
        while (response == null && failure == null) {
            attempt++;
            try {
                response = gateway.call(tool.get(), args, key);
            } catch (RuntimeException e) {
                if (attempt < attempts && pause()) {
                    log.warn("MCP call {} for request {} got no answer (attempt {} of {}): {}; repeating it with the "
                            + "same idempotency key", call.tool(), call.requestId(), attempt, attempts, e.toString());
                } else {
                    failure = e;
                }
            }
        }
        long latencyMs = (System.nanoTime() - start) / 1_000_000;
        if (response != null) {
            ToolResultEvent result = Boolean.TRUE.equals(response.isError())
                    ? ToolResultEvent.of(call, Status.ERROR, null, text(response), latencyMs)
                    : ToolResultEvent.of(call, Status.SUCCESS, structured(response), null, latencyMs);
            // Recorded before the audit: if sending the audit record fails, the listener fails and the redelivered
            // call replays this result instead of running the tool again.
            ledger.record(call, result);
            return audited(call, ToolPolicy.ALLOWED, result);
        }
        log.warn("MCP call {} failed for request {} after {} attempt(s)", call.tool(), call.requestId(), attempt,
                failure);
        String error = "the tool server could not be reached after " + attempt + " attempt(s) ("
                + failure.getClass().getSimpleName() + ")"
                + (Boolean.TRUE.equals(readOnly(definition)) ? "" : "; the call may still have run");
        ToolResultEvent result = ToolResultEvent.of(call, Status.ERROR, null, error, latencyMs);
        if (!repeatable) {
            // The call may have run on the server, and running it again is not safe: replay this outcome.
            ledger.record(call, result);
        }
        return audited(call, ToolPolicy.ALLOWED, result);
    }

    /**
     * Same arguments as the recorded call, ignoring null values (omitted optional arguments) and the number type
     * ({@code 250} and {@code 250.0} are the same budget).
     */
    static boolean sameArguments(Map<String, Object> recorded, Map<String, Object> proposed) {
        return normalized(ToolPolicy.withoutNulls(recorded)).equals(normalized(ToolPolicy.withoutNulls(proposed)));
    }

    private static Object normalized(Object value) {
        return switch (value) {
            case Number n -> new java.math.BigDecimal(n.toString()).stripTrailingZeros();
            case Map<?, ?> m -> m.entrySet().stream().filter(e -> e.getValue() != null).collect(Collectors.toMap(
                    e -> String.valueOf(e.getKey()), e -> normalized(e.getValue())));
            case List<?> l -> l.stream().map(ToolExecutor::normalized).toList();
            case null, default -> value;
        };
    }

    /** Safe to call again after a call that got no answer. */
    private boolean repeatable(McpSchema.Tool tool) {
        return idempotencyKeyTools.contains(tool.name())
                || Boolean.TRUE.equals(readOnly(tool))
                || (tool.annotations() != null && Boolean.TRUE.equals(tool.annotations().idempotentHint()));
    }

    private static Boolean readOnly(McpSchema.Tool tool) {
        return tool.annotations() == null ? null : tool.annotations().readOnlyHint();
    }

    /** Waits {@code app.tools.call-retry-backoff}; false if interrupted (the call is then not repeated). */
    private boolean pause() {
        if (retryBackoff.isZero() || retryBackoff.isNegative()) {
            return true;
        }
        try {
            Thread.sleep(retryBackoff);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private ToolResultEvent audited(ToolCallEvent call, String decision, ToolResultEvent result) {
        audit.record(call, decision, result);
        return result;
    }

    private Map<String, Object> structured(McpSchema.CallToolResult result) {
        if (result.structuredContent() instanceof Map<?, ?> map) {
            return jsonMapper.convertValue(map, new TypeReference<>() {});
        }
        String text = text(result);
        try {
            return jsonMapper.readValue(text, new TypeReference<>() {});
        } catch (JacksonException notJsonObject) {
            return Map.of("text", text);
        }
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .distinct()
                .collect(Collectors.joining("\n"));
    }
}
