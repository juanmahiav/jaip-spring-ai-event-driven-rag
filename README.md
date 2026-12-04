# Event-driven RAG with Spring AI, Kafka and MCP tools

[![CI](https://github.com/juanmahiav/jaip-spring-ai-event-driven-rag/actions/workflows/ci.yml/badge.svg)](https://github.com/juanmahiav/jaip-spring-ai-event-driven-rag/actions/workflows/ci.yml)

Version 0.3.0 · 2026-11-30 · [Changelog](docs/CHANGELOG.md)

A reference implementation of an AI assistant built as event-driven microservices: **Spring Boot 4.2** and
**Spring AI 2.1** services communicate over **Apache Kafka**, answer questions with **RAG** over a **Qdrant**
knowledge base using **Ollama** models, and execute business tools through a real **Model Context Protocol (MCP)**
server. Every request can be followed end to end in **Prometheus/Grafana** and **Tempo**, and tool use is governed
by an allowlist, schema validation and an audit trail.

## What this project demonstrates

- **RAG with citations.** `ai-service` retrieves context from Qdrant with Spring AI (`VectorStore`,
  `OllamaEmbeddingModel`), streams the answer from `OllamaChatModel` through `ChatClient`, and returns the ids of the
  documents it used.
- **Tools over MCP.** `mcp-server` publishes `checkSanctionsList`, `lookupOrder` and `launchCampaign` with
  `@McpTool` over streamable HTTP. The tool list the model sees comes from `tools/list`, not from a hand-written
  prompt. Tools are executed by `tool-service` with `tools/call`.
- **Event-driven tool execution.** The model only *proposes* a tool call (Spring AI user-controlled tool execution).
  The call travels as an event (`ai.tool.calls.v2`), is checked and executed by `tool-service`, and the result comes
  back on `ai.tool.results.v2`. All the context a step needs travels in the event: no per-request state is kept in
  memory.
- **Governance.** Allowlisted tools only, arguments validated against the published JSON schema, a structured audit
  record for every call, a deterministic (non-LLM) sanctions verdict, typed Kafka contracts without wildcard
  deserialization, and input limits at the gateway.
- **Observability.** Metrics from every service in Prometheus, a provisioned Grafana dashboard (latency per service,
  Kafka throughput, tool calls, LLM latency and tokens, errors) and distributed traces in Tempo that follow a request
  through Kafka, the LLM, the vector store and the MCP server.
- **Evaluation.** A labelled question set (English and Spanish) and an evaluation module that compares embedding
  models and scores answers. It is how the default embedding model and similarity threshold were chosen.
- **Quality.** 129 tests, including Testcontainers integration tests with real Kafka and Qdrant and a scripted test
  double instead of the LLM, run by GitHub Actions on every pull request.

## Architecture

```mermaid
flowchart LR
    UI["Browser UI<br/>(served by edge-gateway)"] -- "POST /api/chat" --> GW[edge-gateway]
    GW -- "STOMP over WebSocket" --> UI
    GW -- "ai.requests.v1" --> K[(Kafka)]
    K -- "ai.requests.v1" --> AI[ai-service]
    AI -- "similarity search" --> Q[(Qdrant)]
    AI -- "chat + embeddings" --> O[Ollama]
    AI -. "tools/list<br/>(definitions only)" .-> MCP[mcp-server]
    AI -- "ai.tool.calls.v2" --> K
    K -- "ai.tool.calls.v2" --> TS[tool-service]
    TS -- "tools/list, tools/call<br/>(MCP streamable HTTP)" --> MCP
    TS -- "ai.tool.results.v2<br/>ai.tool.audit.v1" --> K
    K -- "ai.tool.results.v2" --> AI
    AI -- "ai.responses.v1" --> K
    K -- "ai.responses.v1" --> GW
    VS[vector-service] -- "upsert / search" --> Q
    VS -- embeddings --> O
```

| Service | Port | Responsibility |
|---|---|---|
| [edge-gateway](docs/modules/edge-gateway.md) | 8083 | REST ingestion, WebSocket delivery, demo UI |
| [ai-service](docs/modules/ai-service.md) | 8080 | Retrieval, LLM calls, tool proposals, final answers |
| [tool-service](docs/modules/tool-service.md) | 8082 | Tool policy, MCP client, audit trail |
| [mcp-server](docs/modules/mcp-server.md) | 8091 | MCP server exposing the business tools |
| [vector-service](docs/modules/vector-service.md) | 8081 | Document ingestion and search in Qdrant |
| `rag-eval` | – | Offline evaluation of retrieval and answers |

### Request flow with a tool

```mermaid
sequenceDiagram
    participant U as Client
    participant G as edge-gateway
    participant A as ai-service
    participant T as tool-service
    participant M as mcp-server
    U->>G: POST /api/chat "Is John Danger on the sanctions list?"
    G-->>U: 202 QUEUED (subscribe /topic/replies.{session})
    G->>A: ai.requests.v1
    A->>A: retrieve context (Qdrant), tool definitions (MCP tools/list)
    A->>A: stream from the LLM: model proposes checkSanctionsList(name)
    A->>T: ai.tool.calls.v2
    T->>T: allowlist + JSON schema validation
    T->>M: tools/call checkSanctionsList
    M-->>T: {match: true, rule: exact, score: 1.0}
    T->>T: audit record (log + ai.tool.audit.v1)
    T->>A: ai.tool.results.v2
    A->>A: deterministic verdict (sanctions) or second LLM pass (other tools)
    A->>G: ai.responses.v1
    G-->>U: final answer + tool calls + citations (WebSocket)
```

## Tech stack

| | Version |
|---|---|
| Java | 21 |
| Spring Boot | 4.2.0 |
| Spring AI | 2.1.0 (MCP Java SDK 2.2.0) |
| Spring Kafka / Kafka | 4.2.0 / Apache Kafka 4.4 (KRaft) |
| Jackson | 3.1 |
| Qdrant | 1.18 |
| Ollama models | `gpt-oss:20b` (chat), `qwen3-embedding:0.6b` (embeddings) by default |
| Observability | Micrometer, OpenTelemetry (OTLP), Prometheus 3.16, Grafana 13.3, Tempo 2.10 |
| Tests | JUnit 6, Testcontainers 2.0 |

## Quickstart

**Prerequisites:** Docker with about 6 GB of memory for containers, and [Ollama](https://ollama.com) on the host.
Kafka and each Spring service have a memory limit (1 GB and 768 MB). Services restart if they crash or are killed, and
a stack left running starts again with Docker: stop it with `docker compose -f docker/compose.yml stop` to keep it off.

1. Pull the models (the chat model needs about 14 GB of RAM; see [other options](#models)):

   ```bash
   ollama pull gpt-oss:20b
   ```

   ```bash
   ollama pull qwen3-embedding:0.6b
   ```

2. Start everything:

   ```bash
   docker compose -f docker/compose.yml up -d --build
   ```

   The first build takes a few minutes. The `kb-seed` container loads
   [`knowledge-base/documents.json`](knowledge-base/documents.json) (14 documents of a fictional coffee company) into
   Qdrant once `vector-service` is healthy.

3. Open the demo UI at <http://localhost:8083>, press **Connect** and send a question.

| URL | What |
|---|---|
| <http://localhost:8083> | Demo UI (edge-gateway) |
| <http://localhost:3000> | Grafana: *Event RAG → Event-driven RAG* dashboard (anonymous viewer); sign in as `admin` / `admin` to open traces ([why](#following-a-request)) |
| <http://localhost:9090> | Prometheus (<http://localhost:9090/targets>: the five services and Tempo should be `UP`) |
| <http://localhost:8091/mcp> | MCP endpoint (streamable HTTP) |

All ports are bound to `127.0.0.1`. The stack is a local demo with no authentication.

### Models

The chat model must support tool calling. Configure models in `docker/.env` (copy
[`docker/.env.example`](docker/.env.example)):

| Option | Settings |
|---|---|
| Local (default) | `OLLAMA_CHAT_MODEL=gpt-oss:20b` |
| Ollama Cloud | run `ollama signin` on the host, then `OLLAMA_CHAT_MODEL=gpt-oss:120b-cloud` |
| Ollama in a container | `docker compose --profile ollama up -d` and `OLLAMA_BASE_URL=http://ollama:11434` |

Changing the embedding model requires a new `QDRANT_COLLECTION` (vector sizes differ) and a re-seed:
`docker compose -f docker/compose.yml up kb-seed`.

## Try it

Send requests from the UI or with `curl`; answers arrive on the WebSocket topic returned in `subscription`.

```bash
curl -s -X POST localhost:8083/api/chat -H 'Content-Type: application/json' -d '{"sessionId":"demo","query":"How many days do I have to get a full refund?"}'
```

A client that sends its own `requestId` (unique per question within its session) can retry it after a `504` without
a second answer or campaign; the UI does this. A retry of a request that was answered meanwhile gets the answer back
(`200 ANSWERED`). Each request is answered on its own: there is no conversation memory,
so a follow-up must repeat the details (*"the same with 50000 dollars"* does not know which campaign it refers to).

Answers can arrive in another order than the questions were sent. ai-service takes one request at a time
(`ai.requests.v1` has one partition), but a request that needs a tool frees it once the tool call is published, so
the next question can stream its answer before the tool answer of the previous one arrives. Every reply carries its
`requestId`, and the UI shows one answer card per question.

**Scenario 1 – no tool needed (RAG).** *"How many days do I have to get a full refund?"* or *"¿Cuánto cuesta el envío
exprés?"*. The answer is streamed, `toolCalls` is empty and `citations` lists the documents used, e.g.
`["doc:refund-policy"]`.

**Scenario 2 – tool needed.** *"Is John Danger on the sanctions list?"*. The model proposes `checkSanctionsList`,
`tool-service` executes it over MCP and the answer is the fixed compliance template:
`**SANCTIONS MATCH FOUND** for 'John Danger' (rule: exact, confidence: 100%) …`, with
`toolCalls: [{"name":"checkSanctionsList","args":{"name":"John Danger"}}]`.

Other tools: *"What is the status of order A1234?"* (`lookupOrder`, answer written by a second model pass) and
*"Schedule a Facebook campaign for audience 7 with a budget of 2500 dollars and creative CR-1"* (`launchCampaign`,
answer with the id of the `SCHEDULED` campaign).

**Scenario 3 – a governed refusal.** The same campaign request with *"a budget of 50000 dollars"* (repeat the whole
sentence) does not launch a campaign. Depending on the model, either it declines and cites the approval rule in
`doc:campaign-approval`, or it proposes `launchCampaign` and the MCP server rejects the budget (above
`APP_CAMPAIGNS_MAX_BUDGET`, 10000): the answer says the tool failed and the audit record has `status: ERROR`.

**Audit trail.** Every tool call, executed or rejected, leaves one JSON record with its policy decision and trace id:

```bash
docker compose -f docker/compose.yml logs tool-service | grep tool-audit
```

The same records are published on `ai.tool.audit.v1` (stop with Ctrl+C):

```bash
docker compose -f docker/compose.yml exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic ai.tool.audit.v1 --from-beginning
```

**Allowlist.** Set `APP_TOOLS_ALLOWED=checkSanctionsList,lookupOrder` in `docker/.env` and recreate the two services
that read it:

```bash
docker compose -f docker/compose.yml up -d ai-service tool-service
```

The model no longer sees `launchCampaign`, so a campaign request gets no tool call; a call that reached `tool-service`
anyway would be rejected and audited as `not_allowlisted`. Remove the line and recreate the services to restore the
three tools.

**MCP.** Inspect the MCP server directly with any MCP client, e.g.
[MCP Inspector](https://github.com/modelcontextprotocol/inspector) (`npx @modelcontextprotocol/inspector`) pointed at
`http://localhost:8091/mcp` with the *Streamable HTTP* transport: `tools/list` shows the three tools with their JSON
schemas and annotations.

## Observability

- **Metrics** (`/actuator/prometheus` on every service, tagged with `application`; Prometheus pulls them, and the OTLP
  metrics push of the OpenTelemetry starter is turned off): HTTP latency, Kafka listener and producer timers
  (`spring_kafka_listener_seconds`, `spring_kafka_template_seconds`), Kafka client throughput, LLM and embedding
  latency and token usage (`gen_ai_client_operation_seconds`, `gen_ai_client_token_usage_total`), vector search
  latency (`db_vector_client_operation_seconds`), MCP tool calls (`mcp_tool_call_seconds`, `tool_calls_total{status}`)
  and chat outcomes (`ai_chat_requests_total{outcome}`).
- **Dashboard**: provisioned from [`docker/grafana/dashboards/event-rag.json`](docker/grafana/dashboards/event-rag.json)
  (generated by [`generate-dashboard.py`](docker/grafana/generate-dashboard.py)), with exemplars that link latency
  points to traces.
- **Traces**: Micrometer Tracing with the OpenTelemetry bridge exports OTLP to Tempo. Kafka observations carry the
  context in record headers, and `tool-service` forwards the W3C `traceparent` header to the MCP server, so one trace
  shows `edge-gateway → ai-service (Qdrant, embedding, LLM) → tool-service → mcp-server → ai-service → edge-gateway`.
  Logs include the trace id.

### Following a request

Each question is one trace in Tempo, from `POST /api/chat` to the WebSocket push: the Kafka hops, retrieval, each
model pass and the MCP call. To open it:

1. Sign in at <http://localhost:3000/login> as `admin` / `admin` (Grafana's default account; it asks for a new
   password, which can be skipped). Opening a trace uses Explore, which Grafana only allows to editors, and anonymous
   visitors are viewers: without signing in, a click on a trace id goes back to the home dashboard.
2. In the *Traces* row of the dashboard, click a trace id. Alternatively, open Explore → Tempo and search for the
   trace id of an audit record or a log line.
3. The trace view shows the span timeline and, under **Node graph**, the path of that request as a graph with the
   time spent in each step.

Compose keeps no Grafana volume: a changed password survives `stop` and `start`, but after `down` the account is
`admin` / `admin` again.

## Governance and LLMOps

| Control | Where |
|---|---|
| The model only sees allowlisted tools (`APP_TOOLS_ALLOWED`); an MCP server that is down hides only its own tools | `ai-service` – `McpToolDefinitions` |
| Tools are never executed by `ai-service` (`spring.ai.chat.client.tool-calling.enabled=false`, definition-only callbacks) | `ai-service` |
| Allowlist enforced again, undeclared arguments rejected, arguments validated against the tool's JSON schema | `tool-service` – `ToolPolicy` |
| Domain rules (name length, order id format, maximum campaign budget) | `mcp-server` |
| `launchCampaign` schedules one campaign per request even after a restart: tool-service sends an idempotency key in the MCP `_meta` and the server records campaigns by key in a file on a volume | `tool-service`, `mcp-server` – `CampaignStore` |
| A tool runs at most once per request (session, `requestId` and question): a redelivered or retried call gets the recorded result instead of a second execution, and a call with other arguments for the same request is rejected as a conflict | `tool-service` – `ExecutionLedger` |
| An unreachable MCP server is reported as an outage, not as an unknown tool | `tool-service` – `McpToolGateway` |
| A call that gets no answer is repeated with the same idempotency key, only for tools that are safe to repeat (read-only, idempotent, or deduplicated by key), and the outage is not replayed on redelivery | `tool-service` – `ToolExecutor` |
| Audit record per tool call: request, user, session, trace id, tool, arguments, policy decision, status, result, latency, timestamp | `tool-service` – log `tool-audit` and topic `ai.tool.audit.v1` |
| Compliance verdicts are rendered from a template, never paraphrased by the model, and fail closed: only an explicit `match: false` clears a transaction; a missing or malformed result, or a failed check, says not to proceed | `ai-service` – `ToolAnswerComposer` |
| Final answers and tool calls are marked done only after Kafka acknowledged them; a client can retry with the same `requestId` (e.g. after `504 UNCONFIRMED`) without a duplicate answer or execution; the same id with a different question in the same session is rejected with `409`, and the gateway forwards one final answer per request | `ai-service`, `edge-gateway` |
| Answers cite the retrieved documents | `ChatResponse.citations` |
| Prompts versioned with the code and shared with the evaluation | `common` – `PromptTemplates` |
| Typed Kafka events with explicit type mappings; only `com.beanvisionary.common` is trusted | all Kafka consumers |
| Query length limit, malformed session and request ids rejected (`400`) instead of rewritten, explicit WebSocket origins | `edge-gateway` |

The audit trail contains tool arguments and results, which may include personal data. In a real deployment it should
be masked or access-controlled.

### RAG evaluation

[`eval/questions.json`](eval/questions.json) has 34 questions over the knowledge base: 21 in English, 9 in Spanish
and 4 that the corpus cannot answer. Each has the ids of the relevant documents and the facts a correct answer must
contain. [`eval/run-eval.sh`](eval/run-eval.sh) indexes the corpus with each embedding model (one Qdrant collection
per model), measures retrieval and, with `EVAL_ANSWERS=true`, generates answers with the same prompt template as
`ai-service`.

Retrieval on 2026-12-04 (full report: [`eval/reports/latest.md`](eval/reports/latest.md)):

| Embedding model | Hit@1 | Hit@1 (Spanish) | MRR | Best similarity threshold (accuracy over all 34 questions) |
|---|---|---|---|---|
| nomic-embed-text (v0.2.0 default) | 0.87 | 0.56 | 0.91 | 0.42 (85%) |
| nomic-embed-text-v2-moe | 1.00 | 1.00 | 1.00 | 0.38 (97%) |
| embeddinggemma | 1.00 | 1.00 | 1.00 | 0.40 (97%) |
| **qwen3-embedding:0.6b** (v0.3.0 default) | 1.00 | 1.00 | 1.00 | 0.55 (100%) |

Answers with `gpt-oss:20b`, before and after changing the default embedding model and threshold
([baseline report](eval/reports/baseline-v0.2.0-nomic-embed-text.md)):

| Configuration | Fact recall | Abstains when it should not | Abstains when it should |
|---|---|---|---|
| nomic-embed-text, threshold 0.5, prompt `answer-v1` (v0.2.0) | 0.77 | 17% | 100% |
| qwen3-embedding:0.6b + query instruction, threshold 0.45, prompt `answer-v2` (v0.3.0) | 1.00 | 3% | 100% |

The v0.2.0 configuration filtered out the relevant document for most Spanish questions, so the model answered that it
did not know. The threshold was set to 0.45, below the calibrated 0.55, to favour recall. The 3% is one correct
Spanish answer ("…ya no está disponible para cancelación") that the abstention heuristic counts as an abstention. The
evaluation offers the model no tools, while `ai-service` does: with tools attached, `gpt-oss:20b` answered English
questions in Portuguese or Swedish under `answer-v1`, which only the end-to-end test showed. With 34 questions these
numbers are indicative, not statistically robust; fact recall and abstention are heuristics, not a substitute for
human review.

## Configuration

| Variable | Default | Used by |
|---|---|---|
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:29092` | gateway, ai, tool |
| `OLLAMA_BASE_URL` | `http://localhost:11434` (compose: `host.docker.internal`) | ai, vector |
| `OLLAMA_CHAT_MODEL` | `gpt-oss:20b` | ai |
| `OLLAMA_EMBEDDING_MODEL` | `qwen3-embedding:0.6b` | ai, vector |
| `QDRANT_HOST` / `QDRANT_GRPC_PORT` / `QDRANT_COLLECTION` | `localhost` / `6334` / `rag_docs_qwen3` | ai, vector |
| `RAG_SIMILARITY_THRESHOLD` | `0.45` | ai |
| `RAG_QUERY_PREFIX` | Qwen3-Embedding query instruction | ai |
| `MCP_BASE_URL` | `http://localhost:8091` | ai, tool |
| `APP_TOOLS_ALLOWED` | `checkSanctionsList,lookupOrder,launchCampaign` | ai, tool |
| `APP_CAMPAIGNS_MAX_BUDGET` | `10000` | mcp |
| `APP_CHAT_MAX_QUERY_LENGTH` | `2000` | gateway |
| `TRACING_EXPORT_ENABLED` / `OTEL_TRACES_ENDPOINT` | `false` / `http://localhost:4318/v1/traces` | all |
| `TRACING_SAMPLING_PROBABILITY` / `OLLAMA_READ_TIMEOUT` | `1.0` / `5m` | all / ai, vector |
| `APP_CORS_ALLOWED_ORIGINS` | `http://localhost:8000,http://127.0.0.1:8000` | gateway |

Set them in `docker/.env`. `docker/compose.yml` passes every one of them to the containers (CI checks it with
`docker/check-compose-env.py`); optional settings are passed only when set, so an explicitly empty value such as
`RAG_QUERY_PREFIX=""` reaches the service, and an empty `APP_TOOLS_ALLOWED` allows no tools.

## Development

```bash
./mvnw verify
```

Runs all tests (Docker is required for the Testcontainers tests). No local Maven installation is needed.
See [docs/guides/testing.md](docs/guides/testing.md) and [docs/guides/local-setup.md](docs/guides/local-setup.md)
for running a single service from the IDE against the infrastructure in Docker.

```
common/          shared event records, Kafka topics, prompt templates
edge-gateway/    REST + WebSocket entry point and demo UI
ai-service/      RAG, LLM orchestration, tool proposals
tool-service/    tool policy, MCP client, audit
mcp-server/      MCP server with the business tools
vector-service/  ingestion and search
rag-eval/        offline evaluation
docker/          compose, Prometheus, Tempo, Grafana provisioning
knowledge-base/  demo documents
eval/            questions, runner script, reports
```

## Limitations

This is a portfolio project, not a production system:

- No authentication or authorization on the gateway or the MCP endpoint; Grafana allows anonymous viewers and keeps
  its default `admin` account.
- No conversation memory: each request is answered from its own retrieval and a single prompt, so follow-up questions
  must repeat the details.
- One partition per topic, and the idempotency registries (processed requests in `ai-service`, executed tools in
  `tool-service`) are in memory: they are lost on restart and not shared. Scaling out would need keyed partitioning
  and a persistent idempotency store, or an idempotency key honoured by the tool server.
- At most one tool call per request; a multi-step agent loop is out of scope.
- The MCP tools use static JSON data (`mcp-server/src/main/resources/data`).
- The evaluation set is small and the answer metrics are heuristics.

## License

[MIT](LICENSE)
