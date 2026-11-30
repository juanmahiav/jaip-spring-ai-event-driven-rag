# mcp-server

Port 8091. A Model Context Protocol server built with the Spring AI MCP server starter
(`spring-ai-starter-mcp-server-webmvc`), using the streamable HTTP transport at `/mcp`. Any MCP client can use it;
in this project `tool-service` executes the tools and `ai-service` reads their definitions.

## Tools

Defined with `@McpTool` / `@McpToolParam` in `BusinessTools`. Input schemas are generated from the method signatures;
the tool annotations describe their behaviour to clients.

| Tool | Arguments | Annotations | Result |
|---|---|---|---|
| `checkSanctionsList` | `name` (required) | read-only, idempotent | `{name, match, score, rule, matchedEntry}` |
| `lookupOrder` | `orderId` (required) | read-only, idempotent | `{orderId, found, order}` |
| `launchCampaign` | `budget` (required), `channel`, `audienceId`, `creative` | not read-only, not idempotent | `{campaignId, status, budget, channel, audienceId, creative}` |

Data comes from `src/main/resources/data/orders.json` and `sanctions.json`.

Domain validation happens in the server too, so it stays safe when called by other clients: names of 2-200
characters, order ids of one letter and 4-10 digits, campaign budget above 0 and at most `APP_CAMPAIGNS_MAX_BUDGET`
(10,000). A violation returns a tool error (`isError: true`) with a short message.

Sanctions screening (`SanctionsScreening`) normalises names (case, accents, punctuation) and matches the full name
(`exact`) or the same set of name tokens in any order (`token-set`). Partial names are not hits.

## Trying it

```bash
curl -s -D - -o /dev/null -X POST localhost:8091/mcp -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"curl","version":"1"}}}'
```

The response carries an `Mcp-Session-Id` header to use in the following `tools/list` and `tools/call` requests. It is
easier to use [MCP Inspector](https://github.com/modelcontextprotocol/inspector) with the URL
`http://localhost:8091/mcp`.

## Security

The MCP endpoint has no authentication, as the Spring AI documentation warns for the HTTP transports. In the compose
stack it is bound to `127.0.0.1`. A real deployment would add Spring Security (or the `mcp-security` project) and
restrict origins.
