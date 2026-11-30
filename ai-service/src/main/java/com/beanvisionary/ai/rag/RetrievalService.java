package com.beanvisionary.ai.rag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

/** Retrieves the documents used as context for an answer and keeps their ids for citations. */
@Service
public class RetrievalService {

    /** Metadata key holding the id given by the client when the document was ingested. */
    public static final String SOURCE_ID = "source_id";

    private static final Logger log = LoggerFactory.getLogger(RetrievalService.class);

    private final VectorStore vectorStore;
    private final int topK;
    private final double similarityThreshold;
    private final String queryPrefix;

    /**
     * @param queryPrefix task instruction prepended to the query before embedding it, as recommended by some
     *                    embedding models (e.g. Qwen3-Embedding); empty for models that do not use one
     */
    public RetrievalService(VectorStore vectorStore,
                            @Value("${app.rag.top-k:4}") int topK,
                            @Value("${app.rag.similarity-threshold:0.45}") double similarityThreshold,
                            @Value("${app.rag.query-prefix:}") String queryPrefix) {
        this.vectorStore = vectorStore;
        this.topK = topK;
        this.similarityThreshold = similarityThreshold;
        this.queryPrefix = queryPrefix;
        log.info("Retrieval: top-k {}, similarity threshold {}, query prefix {}", topK, similarityThreshold,
                queryPrefix.isEmpty() ? "none" : "configured (" + queryPrefix.length() + " chars)");
    }

    public RetrievedContext retrieve(String query) {
        try {
            List<Document> documents = vectorStore.similaritySearch(SearchRequest.builder()
                    .query(queryPrefix + query)
                    .topK(topK)
                    .similarityThreshold(similarityThreshold)
                    .build());
            List<RetrievedDocument> retrieved = documents.stream()
                    .map(d -> new RetrievedDocument(sourceId(d), d.getText(), d.getScore() == null ? 0 : d.getScore()))
                    .toList();
            log.info("Retrieved {} documents: {}", retrieved.size(), retrieved.stream().map(RetrievedDocument::sourceId).toList());
            return new RetrievedContext(retrieved);
        } catch (RuntimeException e) {
            log.warn("Vector search failed, answering without context: {}", e.toString());
            return new RetrievedContext(List.of());
        }
    }

    static String sourceId(Document document) {
        Object id = document.getMetadata().get(SOURCE_ID);
        return id != null ? id.toString() : document.getId();
    }

    public record RetrievedDocument(String sourceId, String text, double score) {
    }

    public record RetrievedContext(List<RetrievedDocument> documents) {

        public List<String> sourceIds() {
            return documents.stream().map(RetrievedDocument::sourceId).distinct().toList();
        }

        /** Context block for the system prompt, each document tagged with its id. */
        public String asPromptContext() {
            if (documents.isEmpty()) {
                return "(no relevant documents found)";
            }
            return documents.stream()
                    .map(d -> "[" + d.sourceId() + "] " + d.text())
                    .collect(Collectors.joining("\n\n"));
        }
    }
}
