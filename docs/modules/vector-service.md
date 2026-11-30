# vector-service

Port 8081. Ingestion and search over the Qdrant collection used for RAG, with Spring AI `QdrantVectorStore` and the
Ollama embedding model. It owns the collection schema (`initialize-schema: true`); `ai-service` only reads.

## API

`POST /vectors/upsert`

```json
[ { "id": "doc:refund-policy", "text": "Refund policy. ...", "metadata": { "title": "Refund policy" } } ]
```

Returns `{"upserted": 1, "ids": ["doc:refund-policy"]}`. The `id` is stored as `source_id` metadata (it is the
citation returned by `ai-service`) and the Qdrant point id is derived from it, so upserting the same id replaces the
document. `text` is required; `id` is generated when missing.

`GET /vectors/search?q=refund&k=4` returns `[{id, score, text, metadata}]`.

## Configuration

| Property | Default |
|---|---|
| `spring.ai.ollama.embedding.model` | `${OLLAMA_EMBEDDING_MODEL:qwen3-embedding:0.6b}` |
| `spring.ai.vectorstore.qdrant.collection-name` | `${QDRANT_COLLECTION:rag_docs_qwen3}` |
| `spring.ai.vectorstore.qdrant.host` / `port` | `${QDRANT_HOST:localhost}` / `${QDRANT_GRPC_PORT:6334}` |

Changing the embedding model changes the vector size: use a new collection and ingest the documents again.
