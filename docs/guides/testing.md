# Testing

```bash
./mvnw verify
```

runs every test of every module. Docker must be running: the integration tests start Kafka and Qdrant with
Testcontainers. Ollama is **not** needed: the LLM is replaced by a scripted test double and embeddings by a
deterministic hashing model.

## What is covered

| Module | Tests | Kind |
|---|---|---|
| ai-service | `AiServiceIntegrationTest` | Testcontainers Kafka + Qdrant: RAG answer with citations, tool call published (not executed) with the MCP tool definitions passed to the model, null optional arguments, deterministic sanctions verdict, second model pass, a retried request answered once, model outage |
| ai-service | `ToolAnswerComposerTest`, `ToolResultListenerTest`, `RetrievedContextTest` | unit: fail-closed sanctions verdicts, redelivery after a failed publication |
| tool-service | `ToolServiceIntegrationTest` | Testcontainers Kafka: tool executed and audited (with trace id), redelivered call not executed twice, tool outside the allowlist rejected and audited |
| tool-service | `ToolPolicyTest`, `ToolExecutorTest`, `McpToolGatewayTest` | unit: allowlist (empty = none), undeclared arguments, schema violations, null arguments, idempotent replay, MCP outage vs unknown tool |
| mcp-server | `McpProtocolTest` | MCP Java SDK client against the running server: `initialize`, `tools/list` (schemas and annotations), `tools/call`, tool errors |
| mcp-server | `BusinessToolsTest`, `SanctionsScreeningTest` | unit |
| vector-service | `VectorServiceIntegrationTest` | Testcontainers Qdrant: idempotent upsert by source id, search returns source ids |
| edge-gateway | `ChatIngestControllerTest`, `CorsTest` | validation, session sanitising, unconfirmed vs failed sends, CORS preflight (MockMvc) |
| common | `ToolCallEventTest` | unit: null argument values |
| rag-eval | `MetricsTest` | unit: retrieval and answer metrics, dataset integrity |

Test doubles: [`ScriptedChatModel`](../../ai-service/src/test/java/com/beanvisionary/ai/support/ScriptedChatModel.java)
returns scripted text, tool calls or errors and records the prompts it receives;
[`HashingEmbeddingModel`](../../ai-service/src/test/java/com/beanvisionary/ai/support/HashingEmbeddingModel.java)
produces bag-of-words vectors so similar texts are close.

Useful commands:

```bash
./mvnw -pl tool-service -am test
```

```bash
./mvnw -pl ai-service -am test -Dtest=AiServiceIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false
```

## Evaluation (not part of CI)

The RAG evaluation needs Ollama and Qdrant, so it runs on demand:

```bash
docker compose -f docker/compose.yml up -d qdrant
```

```bash
EVAL_ANSWERS=true eval/run-eval.sh
```

It writes `eval/reports/latest.md`, a timestamped report and the raw results (`rag-eval-*.json`). After a change to
the metrics, a report can be regenerated from the raw results of a run without calling Ollama or Qdrant:

```bash
java -jar rag-eval/target/rag-eval-0.3.0.jar --eval.render-from=eval/reports/rag-eval-20261130-0723.json --eval.render-to=eval/reports/latest.md
```

`EVAL_ANSWER_VARIANT` and `EVAL_ANSWER_THRESHOLD` evaluate
answers with another embedding configuration, e.g. the v0.2.0 baseline:

```bash
EVAL_ANSWERS=true EVAL_ANSWER_VARIANT="nomic-embed-text (no prefix, v0.2.0 default)" EVAL_ANSWER_THRESHOLD=0.5 eval/run-eval.sh
```

## Manual end-to-end check

With the compose stack up, open <http://localhost:8083> and run the scenarios of the README, then look at the
*Event-driven RAG* dashboard and the trace of the request in Grafana (Explore → Tempo).
