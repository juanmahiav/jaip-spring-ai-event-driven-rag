# tool-service

Port 8082. The only component that executes tools. It sits between the model's tool proposals and the MCP server.

## Flow

1. `ToolCallConsumer` consumes `ToolCallEvent`s from `ai.tool.calls.v1`.
2. `McpToolGateway` finds the tool in the catalog discovered with MCP `tools/list` (cached for 60 s, refreshed when a
   name is unknown). Clients are initialised lazily, so the service starts before the MCP server.
3. `ToolPolicy` checks the call:
   - the tool is in `app.tools.allowed`;
   - no argument outside the tool's declared properties;
   - the arguments validate against the JSON schema published by the server (MCP SDK `DefaultJsonSchemaValidator`).
4. If allowed, the tool is called with MCP `tools/call` inside an `mcp.tool.call` observation (span and timer per
   tool and outcome). The W3C trace context is forwarded to the server (`McpTracingConfig`).
5. `ToolAuditLog` writes one `ToolAuditEvent` per call, executed or rejected, as a JSON line on the `tool-audit`
   logger and on `ai.tool.audit.v1`.
6. A `ToolResultEvent` (`SUCCESS`, `REJECTED` or `ERROR`, with latency) is published on `ai.tool.results.v1`.

Transport errors are reported without internal details (only the exception type).

## Configuration

| Property | Default |
|---|---|
| `spring.ai.mcp.client.streamable-http.connections.business-tools.url` | `${MCP_BASE_URL:http://localhost:8091}` |
| `spring.ai.mcp.client.request-timeout` | `30s` |
| `app.mcp.catalog-ttl` | `60s` |
| `app.tools.allowed` | `${APP_TOOLS_ALLOWED:checkSanctionsList,lookupOrder,launchCampaign}` |

## Audit record

```json
{"timestamp":"2026-11-30T12:26:45.343Z","requestId":"gov21094","userId":"u1","sessionId":"s1",
 "traceId":"099a91c48f74992b91b9e45c952ac297","tool":"checkSanctionsList","arguments":{"name":"John Danger"},
 "decision":"allowed","status":"SUCCESS",
 "result":{"name":"John Danger","match":true,"score":1.0,"rule":"exact","matchedEntry":"john danger"},
 "error":null,"latencyMs":55}
```

Decisions: `allowed`, `unknown_tool`, `not_allowlisted`, `unexpected_arguments`, `schema_violation`.

## Metrics

`tool_calls_total{tool,status}`, `mcp_tool_call_seconds{tool,outcome}`, Kafka listener/template timers.
