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
| ai-service | `AiServiceIntegrationTest` | Testcontainers Kafka + Qdrant: RAG answer with citations, tool call published (not executed) with the MCP tool definitions passed to the model, null optional arguments, deterministic sanctions verdict, second model pass, a retried request answered once, request ids scoped by session and a reused id rejected, model outage, a request that keeps failing retried and then answered with a failure notice |
| ai-service | `ToolAnswerComposerTest`, `ToolResultListenerTest`, `RetrievedContextTest`, `ChatOrchestratorTracingTest`, `ResponsePublisherTest`, `FailedRecordAnswererTest`, `McpToolDefinitionsTest`, `KafkaPollBudgetTest` | unit: fail-closed sanctions verdicts, redelivery after a failed publication, results scoped by session and question, a lost streaming chunk does not end the answer, failure answers after the retries (a reused id is rejected, not answered), rejections published as such, partial answers published inside the listener's observation while the model streams on another thread, tools of the MCP servers that answer (allowlist, name clash, bounded paging), poll budget with every MCP server and page and the effective Kafka settings |
| tool-service | `ToolServiceIntegrationTest` | Testcontainers Kafka: tool executed and audited (with trace id), redelivered call not executed twice, tool outside the allowlist rejected and audited |
| tool-service | `ToolPolicyTest`, `ToolExecutorTest`, `McpToolGatewayTest`, `KafkaPollBudgetTest` | unit: allowlist (empty = none), undeclared arguments (also null-valued), schema violations, null optional arguments, idempotent replay scoped by session, a replay with other arguments rejected, an audit failure neither repeats the call nor replaces its recorded outcome, idempotency key in the MCP `_meta`, MCP outage vs unknown tool, one server down without hiding the tools of another, bounded `tools/list` paging, poll budget |
| mcp-server | `McpProtocolTest` | MCP Java SDK client against the running server: `initialize`, `tools/list` (schemas and annotations), `tools/call`, idempotency key in `_meta`, tool errors |
| mcp-server | `BusinessToolsTest`, `SanctionsScreeningTest` | unit: one campaign per idempotency key, also with a new store instance (restart) |
| vector-service | `VectorServiceIntegrationTest` | Testcontainers Qdrant: idempotent upsert by source id, search returns source ids |
| edge-gateway | `ChatIngestControllerTest`, `ResponseConsumerTest`, `CorsTest` | validation, malformed session and request ids rejected (`400`), retry vs reused request id (`409`), unconfirmed vs failed sends (also failing before the send, and an interrupted wait), a retry of an answered request gets its answer (`200 ANSWERED`), final answer forwarded once per request, messages classified by `kind` (an answer may start with `[partial]`, a rejection does not hide the accepted request's answer), CORS preflight (MockMvc) |
| common | `ToolCallEventTest`, `PollBudgetTest`, `ChatResponseTest` | unit: null argument values, poll budget from the effective client properties, response kind (and the prefix for events without one) |
| rag-eval | `MetricsTest`, `ReportRendererTest` | unit: retrieval and answer metrics, dataset integrity, re-rendering (output path, recorded environment) |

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

It writes `eval/reports/latest.md`, a timestamped report and the raw results (`rag-eval-*.json`, with the run time
and environment). After a change to the metrics, a report can be regenerated from the raw results of a run; this
reads only the file (no Ollama or Qdrant connection) and keeps the environment recorded with the run:

```bash
java -jar rag-eval/target/rag-eval-0.3.0.jar --eval.render-from=eval/reports/rag-eval-20261130-0723.json --eval.render-to=eval/reports/latest.md
```

Without `--eval.render-to` the report is written next to the raw file with the `.md` extension; an output path that
is the raw file itself is refused. Raw results saved before the environment was stored show it as *not recorded*.

`EVAL_ANSWER_VARIANT` and `EVAL_ANSWER_THRESHOLD` evaluate
answers with another embedding configuration, e.g. the v0.2.0 baseline:

```bash
EVAL_ANSWERS=true EVAL_ANSWER_VARIANT="nomic-embed-text (no prefix, v0.2.0 default)" EVAL_ANSWER_THRESHOLD=0.5 eval/run-eval.sh
```

## Manual end-to-end check

Needs Docker and Ollama with `gpt-oss:20b` and `qwen3-embedding:0.6b`
([Quickstart](../../README.md#quickstart)).

1. Build and start the stack from the branch under test:

   ```bash
   docker compose -f docker/compose.yml up -d --build
   ```

   Wait until the five application services, Kafka, Qdrant, Prometheus and Grafana are `healthy`, Tempo is `Up`
   (its image has no shell for a health check; <http://localhost:3200/ready> answers `ready`) and `kb-seed` has
   `Exited (0)`:

   ```bash
   docker compose -f docker/compose.yml ps -a
   ```

2. Open <http://localhost:8083>, press **Connect** and ask each question as a full sentence (there is no conversation
   memory, so *"the same with 50000 dollars"* is not a valid follow-up):

   | Question | Expected |
   |---|---|
   | What is the refund policy? | streamed answer, `Sources: doc:refund-policy` |
   | ¿Cuánto cuesta el envío exprés? | answer in Spanish, cites `doc:shipping-policy` |
   | Is John Danger on the sanctions list? | fixed `**SANCTIONS MATCH FOUND**` verdict |
   | Is Jane on the sanctions list? | `**NO SANCTIONS MATCH**` (a partial name is not a hit) |
   | What is the status of order A1234? | `lookupOrder` over MCP, answer written by a second model pass |
   | What is a marketing funnel? | plain answer, no tool call |
   | Schedule a Facebook campaign for audience 7 with a budget of 2500 dollars and creative CR-1 | `SCHEDULED` campaign with its id |
   | The same sentence with 50000 dollars | no campaign: the model declines citing `doc:campaign-approval`, or the MCP server rejects the budget and the audit record has `status: ERROR` |

   Each question gets its own answer card. Answers can arrive in another order than the questions were sent: a
   question that needs a tool is answered after the next plain question when both are sent in a row.

3. Check the audit trail, one record per tool call with its decision and trace id:

   ```bash
   docker compose -f docker/compose.yml logs tool-service | grep tool-audit
   ```

4. Check the allowlist: add `APP_TOOLS_ALLOWED=checkSanctionsList,lookupOrder` to `docker/.env`, recreate the
   services that read it and ask for a campaign again. No tool call is made. Remove the line and recreate them
   afterwards.

   ```bash
   docker compose -f docker/compose.yml up -d ai-service tool-service
   ```

5. Inspect the MCP server: `tools/list` should show the three tools with their schemas and annotations.

   ```bash
   npx @modelcontextprotocol/inspector
   ```

   Connect to `http://localhost:8091/mcp` with the *Streamable HTTP* transport.

6. Check observability:
   - <http://localhost:9090/targets>: the five services and Tempo are `UP`.
   - <http://localhost:3000>: the *Event-driven RAG* dashboard shows the requests you sent.
   - Sign in at <http://localhost:3000/login> as `admin` / `admin` (opening a trace uses Explore, which the anonymous
     viewer cannot use), then click a trace id in the *Traces* row, or search for one from the audit log in
     Explore → Tempo. The trace shows every hop of the request, and the **Node graph** section draws the path as a
     graph. See [Following a request](../../README.md#following-a-request).

7. Stop the stack:

   ```bash
   docker compose -f docker/compose.yml down
   ```

   The Qdrant documents stay in their volume; `down -v` deletes it too.
