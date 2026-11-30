#!/usr/bin/env bash
# Runs the offline RAG evaluation against a local Ollama and the Qdrant of the compose stack.
#
#   docker compose -f docker/compose.yml up -d qdrant     # or the whole stack
#   ollama pull nomic-embed-text nomic-embed-text-v2-moe qwen3-embedding:0.6b embeddinggemma
#   eval/run-eval.sh                 # retrieval metrics for every embedding variant
#   EVAL_ANSWERS=true eval/run-eval.sh   # also generates and scores answers with OLLAMA_CHAT_MODEL
#
# Reports are written to eval/reports/ (latest.md is overwritten on every run).
set -euo pipefail
cd "$(dirname "$0")/.."
./mvnw -q -B -DskipTests -pl rag-eval -am package
java -jar rag-eval/target/rag-eval-*.jar "$@"
