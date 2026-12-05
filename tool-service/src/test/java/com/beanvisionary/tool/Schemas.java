package com.beanvisionary.tool;

import io.modelcontextprotocol.spec.McpSchema;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

/** Tool definitions exactly as mcp-server publishes them in tools/list. */
final class Schemas {

    private Schemas() {
    }

    static final JsonMapper JSON = JsonMapper.builder().build();

    static final String LAUNCH_CAMPAIGN = """
            {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object",
             "properties":{"budget":{"type":"number","format":"double"},"channel":{"type":"string"},
                           "audienceId":{"type":"integer","format":"int32"},"creative":{"type":"string"}},
             "required":["budget"]}""";

    static final String LOOKUP_ORDER = """
            {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object",
             "properties":{"orderId":{"type":"string"}},"required":["orderId"]}""";

    /** Annotations of lookupOrder and checkSanctionsList. */
    static final McpSchema.ToolAnnotations READ_ONLY = new McpSchema.ToolAnnotations(null, true, false, true, false, null);
    /** Annotations of launchCampaign: each call schedules a campaign unless it carries a known idempotency key. */
    static final McpSchema.ToolAnnotations SIDE_EFFECT = new McpSchema.ToolAnnotations(null, false, false, false, false,
            null);

    static McpSchema.Tool tool(String name, String schemaJson) {
        return tool(name, schemaJson, null);
    }

    static McpSchema.Tool tool(String name, String schemaJson, McpSchema.ToolAnnotations annotations) {
        Map<String, Object> schema = JSON.readValue(schemaJson, new TypeReference<>() {});
        return McpSchema.Tool.builder().name(name).inputSchema(schema).annotations(annotations).build();
    }
}
