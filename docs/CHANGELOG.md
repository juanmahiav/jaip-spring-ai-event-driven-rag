# Changelog

All notable changes to the Spring AI Event-Driven RAG project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.3.0] - 2026-11-30

### Added
- **Model Context Protocol**: `mcp-server` is now a real MCP server (Spring AI MCP server starter, `@McpTool`,
  streamable HTTP at `/mcp`) with tool annotations. `tool-service` discovers tools with `tools/list` (one catalog per
  server) and executes them with `tools/call` using the Spring AI MCP client; `ai-service` builds the tool list
  offered to the model from the MCP servers instead of a hand-written prompt (a server that is down only hides its
  own tools). `tools/list` paging is bounded (`app.mcp.max-tool-pages`).
- **Governance**: tool allowlist (`APP_TOOLS_ALLOWED`) enforced when offering tools to the model and again before
  execution; argument validation against the published JSON schema; rejection of undeclared arguments (also with a `null` value); structured
  audit record per tool call (`tool-audit` log and `ai.tool.audit.v1`) with trace id.
- **Second model pass** to write the answer after a tool call (deterministic template kept for sanctions; it fails
  closed: only an explicit `match: false` clears a transaction, anything else is inconclusive).
- **Delivery guarantees**: final answers and tool calls wait for the Kafka acknowledgement and are redelivered on
  failure; ai-service ignores requests it already answered and tool-service runs a tool at most once per request
  (audited as `duplicate` on replay; a replay with other arguments is rejected as `argument_conflict`). Requests
  are identified by session and `requestId`; reusing an id in the same
  session for a different question is rejected (`409 REJECTED_REQUEST_ID_REUSED`), and a malformed id with `400`
  instead of being replaced. `POST /api/chat` answers
  `504 UNCONFIRMED` when the broker did not acknowledge in time, so clients can retry with the same `requestId`, and
  `503 UNAVAILABLE` when the record was not published (also when no broker answered within 5 s). The gateway forwards
  the final answer of a request once, even if ai-service published it twice after a late acknowledgement, and gives
  it back (`200 ANSWERED`) to a client that retries after missing it. Every WebSocket message says its `kind`
  (`PARTIAL`, `FINAL`, `REJECTED`); a rejection never completes the request accepted under that id. A record
  that keeps failing in ai-service is retried with a pause (4 attempts) and then answered explicitly instead of being
  skipped without an answer.
- **Idempotent side effects**: tool-service sends an idempotency key (`<sessionId>/<requestId>/<tool>/<question
  hash>`) in the MCP request `_meta`; `launchCampaign` records campaigns by key in a file on the `mcp_data` volume, so
  a redelivered call after a restart returns the same campaign (`replayed: true`) instead of scheduling another. A key
  repeated with other arguments is rejected, and a `requestId` reused later for another question gets a new key.
  A call that gets no answer is repeated with the same key (3 attempts) when the tool is safe to repeat.
- Docker Compose: long-running services restart unless stopped, and Kafka and the Spring services have memory limits,
  with the JVM heap sized from the limit.
- `docker/check-compose-env.py` (run in CI) checks that compose passes every setting the services read.
- **Citations**: final answers include the ids of the retrieved documents; `vector-service` keeps a stable
  `source_id` per document and upserts are idempotent.
- **Observability**: actuator and Prometheus metrics in every service, Grafana provisioned with datasources and the
  *Event-driven RAG* dashboard, distributed tracing with Micrometer Tracing + OpenTelemetry exported to Tempo across
  Kafka and MCP, custom metrics (`tool_calls_total`, `mcp_tool_call_seconds`, `ai_chat_requests_total`).
- **One-command stack**: a multi-stage Dockerfile per service, all services in `docker/compose.yml` with
  healthchecks (except Tempo, whose image has no shell), environment-based configuration (`docker/.env.example`), demo knowledge base loaded by `kb-seed`,
  demo UI served by `edge-gateway`.
- **Tests**: 158 tests, including Testcontainers integration tests with Kafka and Qdrant; the LLM is a scripted test
  double.
- **RAG evaluation**: `rag-eval` module, 34 labelled questions in English and Spanish, embedding model comparison,
  threshold calibration and answer scoring (`eval/run-eval.sh`, reports in `eval/reports/`).
- **CI**: GitHub Actions build and test on every pull request.
- Maven Wrapper (Maven 3.9.16).

### Changed
- Spring Boot 3.5.4 → 4.2.0, Spring AI 1.0.x → 2.1.0, Jackson 2 → 3, Spring Kafka 4.2, Kafka 4.4, Qdrant 1.18,
  Prometheus 3.16, Grafana 13.3.
- `ai-service` uses Spring AI `ChatClient` and `OllamaChatModel` (streaming) instead of a hand-written Ollama HTTP
  client.
- Default embedding model `nomic-embed-text` → `qwen3-embedding:0.6b` with its query instruction, and similarity
  threshold 0.5 → 0.45, based on the evaluation (answer fact recall 0.77 → 0.98; Spanish retrieval Hit@1 0.56 → 1.00).
  Default chat model `gpt-oss:120b-cloud` → `gpt-oss:20b` (local); Ollama Cloud remains an option.
- Tool calls and results are typed events (`ToolCallEvent`, `ToolResultEvent`) that carry user, session, question and
  sources; `ai-service` no longer keeps per-request context in memory. Because the contract changed, the topics are
  now `ai.tool.calls.v2` and `ai.tool.results.v2`.
- Kafka consumers use typed JSON with explicit type mappings and `ErrorHandlingDeserializer`.
- Streamed text is sent as deltas in chunks of about 64 characters (previously the whole text so far, per token). A
  chunk that cannot be sent is skipped instead of ending the answer as a model failure.
- Sanctions screening matches normalised full names or name tokens instead of substrings.
- `POST /api/chat` returns 202, validates the query length and returns 503 when Kafka is unavailable.
- Prompts moved to `common` (`PromptTemplates`, versioned). Template `answer-v2` names the expected answer language
  explicitly: with tool definitions attached, `gpt-oss:20b` answered English questions in Portuguese or Swedish about
  half the time under `answer-v1` ("answer in the language of the question"). Re-evaluated with `answer-v2`: fact
  recall 1.00, abstention on unanswerable questions 100%.
- Documentation rewritten; `docs/guides/local_seup.md` renamed to `local-setup.md`.

### Fixed
- The keyword fallback ran for every answer without a tool call: a question containing "campaign" or "marketing"
  launched a campaign with a budget of 500 and discarded the model's answer.
- Tool-call arguments returned by Ollama as JSON objects were discarded, so the keyword fallback chose the tool.
- An empty or partial name (e.g. "jane") was reported as a sanctions match.
- `tool-service` ignored `mcp.base-url` and called a hard-coded `http://localhost:8091`.
- Prometheus scraped Docker names while services ran on the host, without the `/actuator/prometheus` path; three
  services had no actuator; `edge-gateway` and `mcp-server` were not scraped.
- The `mcp-server` Dockerfile was named `compose.yml` and exposed 8081 instead of 8091.
- `ai-service` and `vector-service` could race to create the Qdrant collection at startup.
- Tool results could be routed to another session (`session-1`) when the in-memory context was lost.

### Removed
- `CustomOllamaService`, `CustomChatModelAdapter`, `ToolParsing` and the keyword-based tool selection.
- REST endpoint `POST /mcp/tools/{tool}` (replaced by MCP).
- Lombok dependencies that were still declared (the 0.2.0 notes said they had been removed).
- Manual topic creation steps and the six-terminal startup from the README.

### Security
- No `spring.json.trusted.packages: "*"`; only `com.beanvisionary.common` is trusted.
- `mcp-server` no longer returns raw exception messages; the misplaced `error.include-stacktrace` block was removed.
- WebSocket origins are configured explicitly (previously `*`); compose ports are bound to `127.0.0.1`.

## [0.2.0] - 2025-10-06

### Added
- **Streaming Response Capabilities**
  - Custom Ollama service with real-time token streaming
  - CustomOllamaService for enhanced streaming control
  - CustomChatModelAdapter for Spring AI integration
  - Real-time response delivery via Kafka and WebSocket

- **Enhanced AI Service**
  - Cloud model support (gpt-oss:120b-cloud)
  - Confidence-based tool result processing
  - Smart duplicate prevention for tool results
  - Enhanced error handling with graceful degradation
  - Comprehensive debug logging

- **Edge Gateway Module**
  - HTTP REST API for chat ingestion (`/api/chat`)
  - WebSocket streaming endpoints (`/ws`, `/ws-sockjs`)
  - SockJS fallback support for browser compatibility
  - Session-based response routing
  - CORS configuration for web client integration
  - Real-time response forwarding from Kafka to WebSocket clients

- **Enhanced Tool Processing**
  - Tool result structure now includes original arguments
  - Improved traceability for tool execution
  - Enhanced debugging for sanctions checking
  - Deterministic response generation based on tool type

- **Infrastructure Improvements**
  - Enhanced Kafka configuration with better serialization
  - Custom Unix timestamp deserializer for Instant support
  - Improved JSON type mappings for Kafka messages
  - Enhanced error handling across all services

- **Documentation**
  - Comprehensive module documentation for all services
  - Detailed testing scenarios and examples
  - Architecture diagrams reorganization
  - Enhanced API documentation with examples

### Changed
- **Model Configuration**
  - Upgraded from `gpt-oss:20b` to `gpt-oss:120b-cloud`
  - Enhanced embedding configuration with nomic-embed-text

- **Kafka Infrastructure**
  - Upgraded to Apache Kafka 4.1.0 (from Bitnami 4.0.0)
  - Enhanced producer/consumer configurations
  - Improved message serialization and type mapping

- **Database Updates**
  - Upgraded Qdrant to v1.13.0 (from v1.11.0)

- **Spring AI**
  - Updated to Spring AI v1.0.2 (from v1.0.1)

- **Code Quality**
  - Removed Lombok dependency across all modules
  - Replaced with explicit constructors and standard Java
  - Enhanced logging with SLF4J
  - Improved exception handling

- **Architecture**
  - Moved from `docs/diagrams/` to `docs/architecture/`
  - Enhanced documentation structure
  - Improved testing procedures

### Fixed
- Enhanced error handling for streaming responses
- Improved tool result confidence scoring
- Better handling of malformed JSON in tool responses
- Robust WebSocket connection management
- Improved CORS handling for web clients

### Removed
- Lombok dependency from all modules
- Old architecture diagrams location
- Deprecated configuration patterns

## [0.1.0] - 2025-08-13

### Added
- **Core Event-Driven Architecture**
  - Apache Kafka integration for asynchronous processing
  - Event-driven microservices communication
  - Kafka topics: `ai.requests.v1`, `ai.responses.v1`, `ai.tool.calls.v1`, `ai.tool.results.v1`

- **AI Service Module**
  - RAG (Retrieval-Augmented Generation) implementation
  - Ollama integration for local LLM inference
  - Qdrant vector database integration for semantic search
  - Tool call detection and processing
  - Spring AI framework integration

- **Vector Service Module**
  - Document embedding generation using Ollama
  - Vector storage and retrieval with Qdrant
  - REST API for document upsert and similarity search
  - Semantic search capabilities for RAG context

- **Tool Service Module**
  - Tool execution via Model Context Protocol (MCP)
  - Kafka-based tool call processing
  - WebClient integration with MCP Server
  - Asynchronous tool result delivery

- **MCP Server Module**
  - RESTful tool execution endpoints
  - Business logic implementation for various tools:
    - `launchCampaign`: Marketing campaign simulation
    - `lookupOrder`: Order information retrieval
    - `checkSanctionsList`: Compliance checking
  - JSON-based tool arguments and responses
  - Spring WebFlux reactive implementation

- **Common Module**
  - Shared data models and DTOs
  - Kafka topic constants
  - Common utilities and configurations

- **Infrastructure**
  - Docker Compose setup for Kafka and Qdrant
  - Prometheus metrics integration
  - Health check endpoints
  - Multi-module Maven project structure

- **Documentation**
  - Architecture overview and flow diagrams
  - Module-specific documentation
  - Setup and testing instructions
  - API examples and usage guides

### Technical Specifications
- **Java 21** runtime requirement
- **Spring Boot 3.5.4** framework
- **Spring AI 1.0.1** for LLM integration
- **Apache Kafka** for event streaming
- **Qdrant** vector database
- **Ollama** for local LLM and embeddings
- **Maven** multi-module build system

### Features
- **Retrieval-Augmented Generation (RAG)**
  - Vector-based document retrieval
  - Context-aware AI responses
  - Semantic search integration

- **Tool Calling System**
  - AI-driven tool selection
  - Asynchronous tool execution
  - Structured tool results processing

- **Observability**
  - Prometheus metrics collection
  - Health monitoring endpoints
  - Comprehensive logging

- **Scalability**
  - Event-driven architecture
  - Microservices decomposition
  - Asynchronous processing patterns

## [Unreleased]

### Planned
- Authentication for the gateway and the MCP endpoint
- Partitioned topics and a shared idempotency store to scale `ai-service` horizontally
- Multi-step tool use (agent loop) with per-step policy checks
- Document prefixes for embedding models that need them (nomic, EmbeddingGemma)

---

## Version Comparison

| Feature | v0.1.0 | v0.2.0 | v0.3.0 |
|---------|--------|--------|--------|
| **Streaming** | ❌ | ✅ Real-time streaming | Spring AI ChatClient |
| **Edge Gateway** | ❌ | ✅ HTTP/WebSocket API | ✅ + input limits, UI served |
| **Tool Result Quality** | Basic | ✅ Confidence scoring | MCP tools/call, policy, audit |
| **Error Handling** | Basic | ✅ Enhanced with fallbacks | Typed events, ErrorHandlingDeserializer |
| **Documentation** | Basic | ✅ Comprehensive | ✅ Rewritten for 0.3.0 |
| **Model Support** | Local only | ✅ Local + Cloud | ✅ Local + Cloud, configurable |
| **WebSocket Support** | ❌ | ✅ Native + SockJS | ✅ Explicit origins |
| **CORS Support** | ❌ | ✅ Full configuration | ✅ |
| **Code Quality** | Lombok | ✅ Standard Java | 158 tests, CI |
| **MCP** | ❌ | REST endpoint | ✅ Real MCP server and client |
| **Observability** | Metrics only | Metrics only | ✅ Metrics, dashboard, traces |
| **RAG evaluation** | ❌ | ❌ | ✅ |

## Migration Guide

### From v0.2.0 to v0.3.0

0. Drain v0.2.0 completely before switching. v0.3.0 reads only `ai.tool.calls.v2` and `ai.tool.results.v2`, so a
   v0.2.0 request that is still in progress when v0.2.0 stops is never answered. Zero lag on the tool topics alone is
   not enough: a request can still be waiting on the model and publish a v1 tool call afterwards.

   1. Stop new questions but keep delivering answers. Block `POST /api/chat` in front of the v0.2.0 `edge-gateway`
      (a proxy or firewall rule; v0.2.0 has no switch for it) and keep `edge-gateway` running, so connected clients
      still receive the answers of questions it already accepted.
   2. Wait until every stage is empty. Each stage feeds the next, so check them in this order until one check shows
      a lag of 0 in all four:

      | Consumer group | Topic | Empty means |
      |---|---|---|
      | `ai-service` | `ai.requests.v1` | every request was handled, including its model call (the offset is committed only after the listener returns, so a request waiting on the model still counts as lag) |
      | `tool-service` | `ai.tool.calls.v1` | every proposed tool call was executed |
      | `ai-service` | `ai.tool.results.v1` | every tool result was turned into a final answer |
      | `edge-gateway` | `ai.responses.v1` | every answer was pushed to the WebSocket clients |

      ```bash
      docker compose -f docker/compose.yml exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --all-groups
      ```

   3. Wait out the records still buffered in a producer. v0.2.0 does not wait for Kafka's acknowledgement: the
      gateway answers `QUEUED`, and the tool-call and tool-result listeners return, while the record may still be in
      the producer's buffer, so a lag of 0 does not prove that nothing more will arrive. A buffered record is appended
      or dropped within `delivery.timeout.ms`, which v0.2.0 leaves at Kafka's default of 2 minutes. Keep every v0.2.0
      service running, wait at least 2 minutes and check again: the stages are drained only when this second check
      also shows a lag of 0 in all four and the same `LOG-END-OFFSET` for each topic as the first one. If an offset
      moved, a buffered record arrived: wait for a lag of 0 again and repeat this step.
   4. Stop all v0.2.0 services, then continue with step 1. If draining is not possible, do a cold switch in a
      maintenance window and tell users that questions sent just before it may not be answered.

1. Start the whole stack with `docker compose -f docker/compose.yml up -d --build`; topics are created automatically.
2. Pull `qwen3-embedding:0.6b` (new default) or set `OLLAMA_EMBEDDING_MODEL`, `QDRANT_COLLECTION` and
   `RAG_QUERY_PREFIX` for another model. Documents are re-indexed into `rag_docs_qwen3` by `kb-seed`.
3. Spring AI property names changed: `spring.ai.ollama.chat.options.model` → `spring.ai.ollama.chat.model`,
   `spring.ai.ollama.embedding.options.model` → `spring.ai.ollama.embedding.model`.
4. Clients calling `POST /mcp/tools/{tool}` must use an MCP client against `/mcp`.
5. `POST /api/chat` returns 202 (was 200), 400 for invalid queries, 503 when Kafka rejected the request, 504
   `UNCONFIRMED` when the acknowledgement did not arrive in time and 200 `ANSWERED` (with the answer) for a retry of a
   request that was already answered. Partial WebSocket messages now contain only the new text, and every message has
   a `kind` (`PARTIAL`, `FINAL` or `REJECTED`): classify by it, not by the `[partial]` prefix.

### From v0.1.0 to v0.2.0

1. **Update Dependencies**
   ```bash
   # Update Docker images
   docker-compose down
   docker-compose -f docker/compose.yml up -d
   ```

2. **Configuration Changes**
   - Update model configuration to use cloud models if desired
   - Add enhanced Kafka serialization settings
   - Configure Edge Gateway CORS settings

3. **Client Integration**
   - Implement WebSocket client for real-time responses
   - Update HTTP API calls to use Edge Gateway endpoints
   - Handle streaming response format

4. **Testing Updates**
   - Use new comprehensive testing scenarios
   - Test both streaming and non-streaming workflows
   - Validate tool result confidence scoring