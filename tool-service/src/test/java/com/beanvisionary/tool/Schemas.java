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

    static McpSchema.Tool tool(String name, String schemaJson) {
        Map<String, Object> schema = JSON.readValue(schemaJson, new TypeReference<>() {});
        return McpSchema.Tool.builder().name(name).inputSchema(schema).build();
    }
}
