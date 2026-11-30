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
| 503 | `UNAVAILABLE` | Kafka did not acknowledge within 5 s |

The response includes `subscription`, the WebSocket topic `/topic/replies.{sessionId}`. Session and request ids must
match `[a-zA-Z0-9_-]{1,64}`; invalid session ids fall back to `default`.

## WebSocket

STOMP endpoints `/ws` and `/ws-sockjs` (SockJS). `ResponseConsumer` forwards every `ChatResponse` from
`ai.responses.v1` to the session topic. Partial chunks start with `[partial]` and contain only new text; the final
message has the full answer, `toolCalls` and `citations`.

Same-origin connections are always allowed; other origins must be listed in `APP_CORS_ALLOWED_ORIGINS` (also used for
CORS on `/api/**`). No wildcards.
