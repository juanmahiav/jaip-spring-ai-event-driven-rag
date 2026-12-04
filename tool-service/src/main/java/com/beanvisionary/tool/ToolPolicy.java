package com.beanvisionary.tool;

import io.modelcontextprotocol.json.schema.JsonSchemaValidator;
import io.modelcontextprotocol.json.schema.jackson3.DefaultJsonSchemaValidator;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Guardrails applied before a tool is executed:
 * <ol>
 *   <li>the tool must be in the allowlist ({@code app.tools.allowed});</li>
 *   <li>the model may not send arguments that the tool does not declare, not even with a null value;</li>
 *   <li>the arguments must validate against the tool's published JSON schema (types, required fields). A null value
 *   of a declared argument counts as omitted, because models send nulls for optional arguments.</li>
 * </ol>
 * Domain rules (e.g. maximum campaign budget) are enforced again by the MCP server.
 */
@Component
public class ToolPolicy {

    public static final String ALLOWED = "allowed";
    public static final String UNKNOWN_TOOL = "unknown_tool";
    public static final String NOT_ALLOWLISTED = "not_allowlisted";
    public static final String UNEXPECTED_ARGUMENTS = "unexpected_arguments";
    public static final String SCHEMA_VIOLATION = "schema_violation";
    /** Not a policy decision: the MCP server could not be reached to check the tool. */
    public static final String TOOL_SERVER_UNAVAILABLE = "tool_server_unavailable";
    /** Not a policy decision: the call was already executed for this request and its result is replayed. */
    public static final String DUPLICATE = "duplicate";
    /**
     * Not a policy decision: the tool already ran for this request with other arguments (the model was asked again
     * and proposed different values). Neither executed nor answered with the recorded result.
     */
    public static final String ARGUMENT_CONFLICT = "argument_conflict";

    private final Set<String> allowed;
    private final JsonSchemaValidator validator;

    public ToolPolicy(@Value("${app.tools.allowed}") List<String> allowed, JsonMapper jsonMapper) {
        // Blank entries are ignored, so APP_TOOLS_ALLOWED="" means no tool may run (fail closed).
        this.allowed = allowed.stream().map(String::trim).filter(n -> !n.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        this.validator = new DefaultJsonSchemaValidator(jsonMapper);
    }

    /** Outcome of the policy check; {@code reason} is safe to show to the user. */
    public record Decision(String code, String reason) {
        public boolean isAllowed() {
            return ALLOWED.equals(code);
        }
    }

    public Decision evaluate(McpSchema.Tool tool, Map<String, Object> args) {
        if (!allowed.contains(tool.name())) {
            return new Decision(NOT_ALLOWLISTED, "tool '" + tool.name() + "' is not in the allowlist");
        }
        Map<String, Object> schema = tool.inputSchema() == null ? Map.of("type", "object") : tool.inputSchema();
        Set<String> declared = schema.get("properties") instanceof Map<?, ?> properties
                ? properties.keySet().stream().map(String::valueOf).collect(Collectors.toSet())
                : Set.of();
        Set<String> unexpected = new LinkedHashSet<>(args.keySet());
        unexpected.removeAll(declared);
        if (!unexpected.isEmpty()) {
            return new Decision(UNEXPECTED_ARGUMENTS, "unexpected argument(s) " + unexpected);
        }
        JsonSchemaValidator.ValidationResponse validation = validator.validate(schema, withoutNulls(args));
        if (!validation.valid()) {
            return new Decision(SCHEMA_VIOLATION, "arguments do not match the tool schema: " + validation.errorMessage());
        }
        return new Decision(ALLOWED, null);
    }

    /** The arguments sent to the tool: declared arguments with a null value are omitted. */
    public static Map<String, Object> withoutNulls(Map<String, Object> args) {
        Map<String, Object> clean = new LinkedHashMap<>();
        args.forEach((k, v) -> {
            if (v != null) {
                clean.put(k, v);
            }
        });
        return clean;
    }
}
