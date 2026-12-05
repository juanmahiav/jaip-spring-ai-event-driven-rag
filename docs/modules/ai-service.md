# ai-service

Port 8080. Answers chat requests with RAG and decides, through the model, whether a tool is needed. It never executes
tools itself.

## Flow

1. `ChatOrchestrator` consumes `ChatRequest` from `ai.requests.v1`.
2. `RetrievalService` searches Qdrant through the Spring AI `VectorStore` (top-k 4, similarity threshold 0.45, query
   instruction for Qwen3-Embedding) and keeps the `source_id` of each document.
3. `McpToolDefinitions` asks every configured MCP server for its tools (`initialize` once, then `tools/list` on each
   request) and keeps those in `app.tools.allowed`. Each server is asked on its own: one that is down or fails only
   hides its own tools, and the model gets those of the servers that answered (none if no server answered). If two
   servers publish the same name, the first configured one wins, as in tool-service. The definitions are wrapped in
   `DefinitionOnlyToolCallback`, which cannot execute anything.
4. The prompt (`PromptTemplates.ANSWER_SYSTEM` with the retrieved context, plus the user question) is streamed through
   `ChatClient` on top of `OllamaChatModel`. `spring.ai.chat.client.tool-calling.enabled=false` makes `ChatClient`
   return the tool calls proposed by the model instead of executing them.
5. Streamed text is published as partial `ChatResponse`s (`kind=PARTIAL`, chunks of about 64 characters) on
   `ai.responses.v1`. The model streams on a Reactor thread; each chunk is handled inside the Kafka listener's
   observation, so the partial answers belong to the request's trace like the final one. Chunks are not
   acknowledged: one that cannot be sent is logged and skipped, since the final answer carries the whole text.
6. If the model proposed a tool, a `ToolCallEvent` (with user, session, question and sources) is published on
   `ai.tool.calls.v2`. Otherwise the final `ChatResponse` is published with the citations.
7. `ToolResultListener` consumes `ToolResultEvent`s from `ai.tool.results.v2` and `ToolAnswerComposer` writes the
   final answer:
   - `checkSanctionsList`: fixed template, the model is not involved;
   - other successful tools: second model pass with `PromptTemplates.TOOL_ANSWER_*` and no tools;
   - rejected or failed calls: plain explanation.
   The sanctions verdict fails closed: only `match: false` clears a transaction; a missing or malformed result is
   reported as inconclusive and a failed check as not completed.
8. Final answers and tool calls wait for the Kafka acknowledgement (`app.kafka.publish-timeout`); if it does not
   arrive the listener fails and the record is redelivered. Requests and tool results are marked as processed
   (`ProcessedRequests`, one hour, keyed by session, `requestId` and question) only after that acknowledgement, so
   redeliveries and client retries with the same session, `requestId` and question are ignored once answered, and
   failed publications are retried. A model failure is answered
   with an apology (`outcome=model_error`), which is final like any other answer: the user asks again with a new
   `requestId` (the UI does this for every question). The same `requestId` in another
   session is another request. A processed `requestId` sent again in the same session with a different question is
   not ignored silently: it gets an explicit rejection (the gateway normally rejects it first with `409`), published
   with `kind=REJECTED`. A rejection is not a final answer: after a gateway restart that forgot the original claim,
   the answer of the question first accepted under that id (e.g. a tool result still on its way) still reaches the
   client.
   An acknowledgement that arrives after `app.kafka.publish-timeout` makes the record look failed, so the answer can
   be published twice; the gateway forwards only the first final answer of a request.
9. A record whose listener keeps failing is tried four times in all (`app.kafka.retry.*`), with a pause of 2, 4 and
   8 s between attempts; a chat request runs the model again on each attempt. Then `FailedRecordAnswerer` publishes a
   final answer instead of skipping the record silently: an apology for a chat request (it may already have proposed
   a tool call, so it asks to check before repeating an action), or the tool result rendered without the model.
   When Kafka itself is failing that publication fails too, and the record is only logged.

## Configuration

| Property | Default |
|---|---|
| `spring.ai.ollama.chat.model` | `${OLLAMA_CHAT_MODEL:gpt-oss:20b}` |
| `spring.ai.ollama.embedding.model` | `${OLLAMA_EMBEDDING_MODEL:qwen3-embedding:0.6b}` |
| `spring.ai.vectorstore.qdrant.collection-name` | `${QDRANT_COLLECTION:rag_docs_qwen3}` (schema owned by vector-service) |
| `app.rag.top-k` / `similarity-threshold` / `query-prefix` | `4` / `0.45` / Qwen3 instruction |
| `app.tools.allowed` | `checkSanctionsList,lookupOrder,launchCampaign` |
| `spring.ai.mcp.client.request-timeout` / `app.mcp.max-tool-pages` | `30s` / `3` (`tools/list` pages per server) |
| `app.chat.timeout` / `partial-chunk-chars` | `5m` / `64` |
| `app.kafka.retry.attempts` / `initial-backoff` / `max-backoff` | `4` / `2s` / `10s` |
| `spring.kafka.consumer.max-poll-records` / `max-poll-interval` | `1` / `15m` |
| `spring.kafka.consumer.properties.connections.max.idle.ms` | `960000` (above the poll interval) |
| `spring.http.clients.read-timeout` | `${OLLAMA_READ_TIMEOUT:5m}` |

Kafka takes a partition away from a consumer that does not poll again within `max-poll-interval`, and delivers the
records of that poll again, also those that were completed. Each poll therefore returns one record, and
`KafkaPollBudget` fails startup unless the slowest request fits the interval: the embedding call, the MCP discovery
(`initialize` and up to `app.mcp.max-tool-pages` pages of `tools/list` for every server; later pages are ignored), the
model stream (`app.chat.timeout`) and the publication, each bounded by its timeout, plus the retry pause or the failure
answer that may follow in the same poll (12 min 50 s with the defaults). A longer `OLLAMA_READ_TIMEOUT` or chat timeout,
or more MCP servers, needs a longer interval. The Qdrant search has no timeout of its own. The check reads the settings
the Kafka clients are built with, so an override under `spring.kafka.properties` or `spring.kafka.consumer.properties` /
`producer.properties` (e.g. `max.poll.interval.ms`, `max.block.ms`) counts.

## Metrics

`ai_chat_requests_total{outcome=answered|tool_call|model_error}`, plus the Spring AI observations
(`gen_ai_client_operation_seconds`, `gen_ai_client_token_usage_total`, `spring_ai_chat_client_seconds`,
`db_vector_client_operation_seconds`) and the Kafka listener/template timers.
