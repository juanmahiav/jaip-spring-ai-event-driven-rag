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

Retrying with the same `requestId` is safe in every case: ai-service ignores a request it already answered and
tool-service runs a tool at most once per request.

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
