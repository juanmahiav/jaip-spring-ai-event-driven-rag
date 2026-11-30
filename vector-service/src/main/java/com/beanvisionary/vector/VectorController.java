package com.beanvisionary.vector;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Ingestion and search over the Qdrant collection used for RAG.
 * <p>
 * Each document keeps the id given by the client in the {@value #SOURCE_ID} metadata field; ai-service returns it
 * as a citation. The Qdrant point id is derived from it, so upserting the same id replaces the document.
 */
@RestController
@RequestMapping("/vectors")
public class VectorController {

    static final String SOURCE_ID = "source_id";

    private final VectorStore store;

    public VectorController(VectorStore store) {
        this.store = store;
    }

    /** Document to ingest: a stable id (used for citations), the text, and optional metadata. */
    public record DocumentInput(String id, String text, Map<String, Object> metadata) {
    }

    public record UpsertResult(int upserted, List<String> ids) {
    }

    public record SearchHit(String id, double score, String text, Map<String, Object> metadata) {
    }

    @PostMapping("/upsert")
    public UpsertResult upsert(@RequestBody List<DocumentInput> docs) {
        List<Document> documents = docs.stream().map(VectorController::toDocument).toList();
        store.add(documents);
        return new UpsertResult(documents.size(),
                documents.stream().map(d -> d.getMetadata().get(SOURCE_ID).toString()).toList());
    }

    @GetMapping("/search")
    public List<SearchHit> search(@RequestParam("q") String q,
                                  @RequestParam(name = "k", defaultValue = "4") int k) {
        return store.similaritySearch(SearchRequest.builder().query(q).topK(k).build()).stream()
                .map(d -> new SearchHit(String.valueOf(d.getMetadata().getOrDefault(SOURCE_ID, d.getId())),
                        d.getScore() == null ? 0 : d.getScore(), d.getText(), d.getMetadata()))
                .toList();
    }

    static Document toDocument(DocumentInput input) {
        if (input.text() == null || input.text().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "text is required");
        }
        String sourceId = input.id() == null || input.id().isBlank() ? UUID.randomUUID().toString() : input.id();
        Map<String, Object> metadata = new HashMap<>(input.metadata() == null ? Map.of() : input.metadata());
        metadata.put(SOURCE_ID, sourceId);
        return Document.builder()
                .id(UUID.nameUUIDFromBytes(sourceId.getBytes(StandardCharsets.UTF_8)).toString())
                .text(input.text())
                .metadata(metadata)
                .build();
    }
}
