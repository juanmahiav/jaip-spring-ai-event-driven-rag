# tool-service

Port 8082. The only component that executes tools. It sits between the model's tool proposals and the MCP server.

## Flow

1. `ToolCallConsumer` consumes `ToolCallEvent`s from `ai.tool.calls.v2`. If the tool already ran for this session,
   `requestId` and question, `ExecutionLedger` replays the recorded result (audited as `duplicate`) instead of running
   it again. If the arguments differ (the model was asked again after a lost acknowledgement and proposed other
   values), the call is rejected (`argument_conflict`): neither run again nor answered with the result of other
   arguments. Null values and number types (`250` / `250.0`) are ignored in the comparison. The same `requestId` in
   another session, or later with another question, is another request.
2. `McpToolGateway` finds the tool in the catalogs discovered with MCP `tools/list`: one catalog per configured server,
   cached for 60 s and refreshed when a name is unknown, so a server that is down does not hide the tools of the
   others. Clients are initialised lazily, so the service starts before the MCP server. A tool is reported unknown
   only when every server answered and none publishes it; if a server could not be asked, the call is answered as an
   error and audited as `tool_server_unavailable`.
3. `ToolPolicy` checks the arguments as the model proposed them:
   - the tool is in `app.tools.allowed`;
   - no argument outside the tool's declared properties, not even with a `null` value;
   - the arguments validate against the JSON schema published by the server (MCP SDK `DefaultJsonSchemaValidator`).
     A `null` value of a declared argument counts as omitted, because models send nulls for optional arguments, and
     it is not sent to the server.
4. If allowed, the tool is called with MCP `tools/call` inside an `mcp.tool.call` observation (span and timer per
   tool and outcome). The W3C trace context is forwarded to the server (`McpTracingConfig`), and the request `_meta`
   carries the idempotency key `<sessionId>/<requestId>/<tool>/<question hash>` (`com.beanvisionary/idempotency-key`;
   the hash is the first 16 hex characters of the SHA-256 of the question, so a `requestId` reused for another question
   is another request).
5. `ToolAuditLog` writes one `ToolAuditEvent` per call, executed or rejected, as a JSON line on the `tool-audit`
   logger and on `ai.tool.audit.v1`.
6. A `ToolResultEvent` (`SUCCESS`, `REJECTED` or `ERROR`, with latency) is published on `ai.tool.results.v2`, and
   the listener waits for the acknowledgement (redelivery on failure; the ledger prevents a second execution).

Every answered call, success or tool error, is recorded in the ledger for `app.tools.idempotency-ttl` (24 h). A call
that gets no answer (connection refused, timeout, an MCP server restart that dropped the session) is handled by
whether the tool is safe to repeat:

- read-only or idempotent per its MCP annotations (`lookupOrder`, `checkSanctionsList`), or listed in
  `app.tools.idempotency-key-tools` because the server runs it once per key (`launchCampaign`): it is called again
  with the same idempotency key, up to `app.tools.call-attempts` (3) times with `app.tools.call-retry-backoff` (1 s)
  in between. If no attempt is answered, the failure is reported but not recorded, so a redelivery tries again
  instead of replaying the outage;
- any other tool is called once, and its failure is recorded and replayed, because the call may have run.

Only the MCP call is repeated. The outcome is recorded before the audit record is sent: if that send fails, the
listener fails and the redelivered call replays the recorded outcome (audited as `duplicate`) instead of calling the
tool again.

The ledger is in memory: it is lost on restart and not shared between instances. After a restart, `launchCampaign`
still runs once per request because the MCP server honours the idempotency key; a read-only tool may run again, which
has no side effect.

Transport errors are reported without internal details (only the exception type and the number of attempts; for a
tool that is not read-only, also that the call may still have run).

## Configuration

| Property | Default |
|---|---|
| `spring.ai.mcp.client.streamable-http.connections.business-tools.url` | `${MCP_BASE_URL:http://localhost:8091}` |
| `spring.ai.mcp.client.request-timeout` | `30s` |
| `app.mcp.catalog-ttl` / `max-tool-pages` | `60s` / `3` (`tools/list` pages per server; later pages are ignored) |
| `app.tools.allowed` | `${APP_TOOLS_ALLOWED:checkSanctionsList,lookupOrder,launchCampaign}` (empty = no tools) |
| `app.tools.idempotency-ttl` | `24h` |
| `app.tools.call-attempts` / `call-retry-backoff` | `3` / `1s` |
| `app.tools.idempotency-key-tools` | `launchCampaign` |
| `app.kafka.publish-timeout` | `10s` |
| `spring.kafka.consumer.max-poll-records` / `max-poll-interval` | `1` / `10m` |
| `spring.kafka.consumer.properties.connections.max.idle.ms` | `660000` (above the poll interval) |

As in ai-service, each poll returns one record and `KafkaPollBudget` fails startup unless the slowest tool call fits
`max-poll-interval`: catalog refresh of every server (`initialize` and up to `app.mcp.max-tool-pages` pages), every
attempt of the tool call, audit record and result, each bounded by its timeout (4 min 2 s with the defaults). Raw
overrides under `spring.kafka.properties` or `spring.kafka.consumer.properties` / `producer.properties` count, as they
do for the Kafka clients.

## Audit record

```json
{"timestamp":"2026-11-30T12:26:45.343Z","requestId":"gov21094","userId":"u1","sessionId":"s1",
 "traceId":"099a91c48f74992b91b9e45c952ac297","tool":"checkSanctionsList","arguments":{"name":"John Danger"},
 "decision":"allowed","status":"SUCCESS",
 "result":{"name":"John Danger","match":true,"score":1.0,"rule":"exact","matchedEntry":"john danger"},
 "error":null,"latencyMs":55}
```

Decisions: `allowed`, `unknown_tool`, `not_allowlisted`, `unexpected_arguments`, `schema_violation`, and three that
are not policy rejections: `tool_server_unavailable` (discovery failed), `duplicate` (result replayed) and
`argument_conflict` (the tool already ran for the request with other arguments).

## Metrics

`tool_calls_total{tool,status}`, `mcp_tool_call_seconds{tool,outcome}`, Kafka listener/template timers.
