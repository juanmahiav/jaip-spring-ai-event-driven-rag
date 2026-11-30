package com.beanvisionary.eval;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * @param corpus     documents to index (the same file the stack ingests)
 * @param questions  labelled questions
 * @param outputDir  where reports are written
 * @param topK       documents retrieved per question
 * @param qdrantHost Qdrant host (gRPC)
 * @param qdrantPort Qdrant gRPC port
 * @param variants   embedding configurations to compare
 * @param answers    optional end-to-end answer evaluation with the chat model
 * @param renderFrom raw results of a previous run ({@code rag-eval-*.json}): only re-render its report, without
 *                   calling Ollama or Qdrant
 * @param renderTo   Markdown file written in render mode (default: next to the JSON file)
 */
@ConfigurationProperties("eval")
public record EvalProperties(String corpus, String questions, String outputDir, int topK, String qdrantHost,
                             int qdrantPort, List<Variant> variants, Answers answers, String renderFrom,
                             String renderTo) {

    /**
     * @param name           label in the report
     * @param model          Ollama embedding model
     * @param queryPrefix    text prepended to queries (task instruction recommended by the model card)
     * @param documentPrefix text prepended to documents before embedding
     */
    public record Variant(String name, String model, String queryPrefix, String documentPrefix) {
        public String queryPrefix() {
            return queryPrefix == null ? "" : queryPrefix;
        }

        public String documentPrefix() {
            return documentPrefix == null ? "" : documentPrefix;
        }

        public boolean prefixed() {
            return !queryPrefix().isEmpty() || !documentPrefix().isEmpty();
        }
    }

    /**
     * @param enabled             run the answer evaluation
     * @param variant             name of the variant used for retrieval (should match production)
     * @param similarityThreshold same value as ai-service app.rag.similarity-threshold
     */
    public record Answers(boolean enabled, String variant, double similarityThreshold) {
    }
}
