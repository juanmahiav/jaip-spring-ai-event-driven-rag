# Local setup

The quickest way to run the project is the full Docker Compose stack described in the [README](../../README.md#quickstart).
This guide covers running one or more services from the IDE or the command line while the rest runs in Docker.

## Requirements

- JDK 21 (the Maven wrapper downloads Maven 3.9.16; no local Maven installation is needed)
- Docker (Compose v2)
- Ollama on the host with a tool-calling chat model and the embedding model:

  ```bash
  ollama pull gpt-oss:20b
  ```

  ```bash
  ollama pull qwen3-embedding:0.6b
  ```

## Infrastructure only

```bash
docker compose -f docker/compose.yml up -d kafka qdrant tempo prometheus grafana
```

Kafka is reachable from the host at `localhost:29092`, Qdrant at `localhost:6334` (gRPC) and `localhost:6333` (REST),
and Tempo accepts OTLP at `localhost:4318`.

## Running services on the host

Each service defaults to `localhost` endpoints, so it can run without extra configuration:

```bash
./mvnw -q -DskipTests install
```

```bash
./mvnw -pl mcp-server spring-boot:run
```

Start the others in the same way (`vector-service`, `tool-service`, `ai-service`, `edge-gateway`). A service started on
the host can be mixed with the containers: for example stop the `ai-service` container
(`docker compose -f docker/compose.yml stop ai-service`) and run it from the IDE.

To export traces from a service on the host, set:

```bash
export TRACING_EXPORT_ENABLED=true
```

Prometheus scrapes the containers by their compose names, so services running on the host are not scraped.

## Loading documents

```bash
curl -s -X POST localhost:8081/vectors/upsert -H 'Content-Type: application/json' --data-binary @knowledge-base/documents.json
```

Upserting a document with an existing `id` replaces it. Search:

```bash
curl -s 'localhost:8081/vectors/search?q=refund&k=3'
```

## Changing models

| Setting | Variable |
|---|---|
| Chat model (must support tools) | `OLLAMA_CHAT_MODEL` (`gpt-oss:20b`; Ollama Cloud: `gpt-oss:120b-cloud` after `ollama signin`) |
| Embedding model | `OLLAMA_EMBEDDING_MODEL` + a new `QDRANT_COLLECTION` + re-seed |
| Query instruction for the embedding model | `RAG_QUERY_PREFIX` (empty for models without instructions, e.g. `nomic-embed-text`) |
| Similarity threshold | `RAG_SIMILARITY_THRESHOLD`; calibrate it with `eval/run-eval.sh` |

## Troubleshooting

- **Answers say the model is unavailable**: check that Ollama is running and the model is pulled
  (`ollama list`). Large models can take a minute to load on the first request; `OLLAMA_READ_TIMEOUT` defaults to 5m.
- **`kb-seed` exited with an error**: `vector-service` could not reach Ollama or the embedding model is missing. Fix
  it and run `docker compose -f docker/compose.yml up kb-seed`.
- **Vector size errors after changing the embedding model**: use a new `QDRANT_COLLECTION`.
- **Containers cannot reach Ollama on Linux**: start Ollama with `OLLAMA_HOST=0.0.0.0` or use the `ollama` profile.
