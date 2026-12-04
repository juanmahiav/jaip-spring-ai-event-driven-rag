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
| 200 | `ANSWERED` | a retry of a request that was already answered: `answer` holds its final `ChatResponse`, nothing is published |
| 400 | `REJECTED_EMPTY_QUERY` / `REJECTED_QUERY_TOO_LONG` | empty query or longer than `APP_CHAT_MAX_QUERY_LENGTH` (2000) |
| 400 | `REJECTED_INVALID_SESSION_ID` / `REJECTED_INVALID_REQUEST_ID` | an id is present but does not match `[a-zA-Z0-9_-]{1,64}` |
| 409 | `REJECTED_REQUEST_ID_REUSED` | the `requestId` was already used in this session for a different question |
| 503 | `UNAVAILABLE` | not published: Kafka rejected the record, or no broker answered within 5 s (`max.block.ms`) |
| 504 | `UNCONFIRMED` | no acknowledgement within 5 s, or the wait was interrupted (shutdown); the request may still be processed |

After a `504`, retry with the same `requestId`, session and question. If the request was answered in the meantime (for
example while the client was disconnected from the WebSocket), the retry gets the answer back with `200 ANSWERED`
instead of waiting for a reply that will not come. What protects a retry (or a Kafka redelivery):

- ai-service ignores a request it already answered (`ProcessedRequests`, 1 h);
- tool-service replays a tool it already ran for the request instead of calling it again (`ExecutionLedger`, 24 h);
- `launchCampaign`, the only tool with a side effect, receives an idempotency key
  (`<sessionId>/<requestId>/<tool>/<question hash>`) in the MCP request `_meta` and records campaigns by key in a file
  on a Docker volume, so it schedules one campaign per request even after tool-service or mcp-server restarts.

The question is part of the tool-service and MCP keys because the gateway and ai-service forget a `requestId` after
an hour: a `requestId` reused later for another question is a new request, not a replay of the first one.

Limits: the registries of ai-service, tool-service and the gateway are in memory and per instance. After an ai-service
restart a retried request is processed again (the gateway still forwards one final answer per request, and no second
campaign is scheduled); after a tool-service restart a read-only tool may run again.

Request ids are scoped by session: the same `requestId` sent from two sessions is two requests. Within a session the
gateway remembers which question each id was used for and its final answer once forwarded (`RequestTracker`,
`app.dedup.ttl`, 1 h after its last use): a retry of the same question is published again, or answered with the stored
answer if there is one, while the same id with a different question gets `409`. An answer that arrives after a gateway
restart, for a request claimed before it, is not stored (the gateway cannot tell which question it answers): it is
still forwarded once, but a later retry is published again.

The response includes `subscription`, the WebSocket topic `/topic/replies.{sessionId}`. Session and request ids must
match `[a-zA-Z0-9_-]{1,64}`. A missing `requestId` is generated and a missing `sessionId` is `default`; an id that is
present but malformed is rejected with `400`, not replaced, so a retry keeps its `requestId` and the answer goes to the
topic the client subscribed to.

## WebSocket

STOMP endpoints `/ws` and `/ws-sockjs` (SockJS). `ResponseConsumer` forwards each `ChatResponse` from `ai.responses.v1`
to the session topic. `kind` says what each message is: `PARTIAL` chunks contain only new text (after a `[partial]`
prefix kept for older clients), the `FINAL` message has the full answer, `toolCalls` and `citations`, and `REJECTED`
says the `requestId` is already bound to another question. Consumers classify by `kind`, never by the text, so an answer
may start with `[partial]`; a message without `kind` (older services) is classified by the prefix. Every message carries
its `requestId`, so a client with several questions in flight routes each reply to its question. The bundled UI creates
a `requestId` per question (`crypto.randomUUID`, or random bytes outside a secure context), shows one answer card per
request and offers a retry after a `504` or `503`. The card keeps the session and user it was sent with, and its Retry
button is enabled only while the page is subscribed to that session, so a retry is always the same request and its
answer is delivered where the card listens.

ai-service publishes at least once: if a broker acknowledgement arrives after it stopped waiting, the input is
redelivered and the final answer is published again. The gateway forwards the final answer of a request (session and
`requestId`) once, and drops later copies and partial chunks that arrive after it (counter
`gateway_responses_dropped_total`). A `REJECTED` message is always forwarded and does not complete the request, so it
cannot hide the answer of the question first accepted under that id.

Same-origin connections are always allowed; other origins must be listed in `APP_CORS_ALLOWED_ORIGINS`, which is also
registered as the CORS configuration of `/api/**` in Spring MVC (`CorsConfig`). No wildcards.
