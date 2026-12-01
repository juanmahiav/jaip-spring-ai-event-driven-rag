# edge-gateway

Port 8083. Entry point for clients: accepts chat requests over REST, publishes them to Kafka and pushes the answers to
the browser over STOMP/WebSocket. It also serves the demo UI at `/`.

## API

`POST /api/chat`

```json
{ "requestId": "optional", "userId": "u1", "sessionId": "demo", "query": "How many days do I have to get a full refund?", "metadata": {} }
```

| Status | Body `status` | When |
|---|---|---|
| 202 | `QUEUED` | published on `ai.requests.v1` |
| 400 | `REJECTED_EMPTY_QUERY` / `REJECTED_QUERY_TOO_LONG` | empty query or longer than `APP_CHAT_MAX_QUERY_LENGTH` (2000) |
| 409 | `REJECTED_REQUEST_ID_REUSED` | the `requestId` was already used in this session for a different question |
| 503 | `UNAVAILABLE` | Kafka rejected the record |
| 504 | `UNCONFIRMED` | no acknowledgement within 5 s; the request may still be processed |

After a `504`, retry with the same `requestId` and the same question. What protects a retry (or a Kafka redelivery):

- ai-service ignores a request it already answered (`ProcessedRequests`, 1 h);
- tool-service replays a tool it already ran for the request instead of calling it again (`ExecutionLedger`, 24 h);
- `launchCampaign`, the only tool with a side effect, receives an idempotency key (`<sessionId>/<requestId>/<tool>`)
  in the MCP request `_meta` and records campaigns by key in a file on a Docker volume, so it schedules one campaign
  per request even after tool-service or mcp-server restarts.

Limits: the first two registries are in memory and per instance. After an ai-service restart a retried request is
answered again (a second answer, never a second campaign), and after a tool-service restart a read-only tool may run
again.

Request ids are scoped by session: the same `requestId` sent from two sessions is two requests. Within a session the
gateway remembers which question each id was used for (`RequestTracker`, `app.dedup.ttl`, 1 h after its last use): a
retry of the same question is published again, while the same id with a different question gets `409`.

The response includes `subscription`, the WebSocket topic `/topic/replies.{sessionId}`. Session and request ids must
match `[a-zA-Z0-9_-]{1,64}`; invalid session ids fall back to `default`.

## WebSocket

STOMP endpoints `/ws` and `/ws-sockjs` (SockJS). `ResponseConsumer` forwards every `ChatResponse` from
`ai.responses.v1` to the session topic. Partial chunks start with `[partial]` and contain only new text; the final
message has the full answer, `toolCalls` and `citations`.

Same-origin connections are always allowed; other origins must be listed in `APP_CORS_ALLOWED_ORIGINS`, which is also
registered as the CORS configuration of `/api/**` in Spring MVC (`CorsConfig`). No wildcards.
