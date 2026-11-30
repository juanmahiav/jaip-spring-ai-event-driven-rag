package com.beanvisionary.ai.rag;

import com.beanvisionary.ai.rag.RetrievalService.RetrievedContext;
import com.beanvisionary.ai.rag.RetrievalService.RetrievedDocument;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievedContextTest {

    @Test
    void promptContextTagsEachDocumentWithItsSourceId() {
        RetrievedContext context = new RetrievedContext(List.of(
                new RetrievedDocument("doc:a", "Alpha text", 0.9),
                new RetrievedDocument("doc:b", "Beta text", 0.8),
                new RetrievedDocument("doc:a", "Alpha chunk 2", 0.7)));

        assertThat(context.asPromptContext()).contains("[doc:a] Alpha text").contains("[doc:b] Beta text");
        assertThat(context.sourceIds()).containsExactly("doc:a", "doc:b");
    }

    @Test
    void emptyContextIsExplicit() {
        assertThat(new RetrievedContext(List.of()).asPromptContext()).contains("no relevant documents");
    }

    @Test
    void sourceIdComesFromMetadataWithFallbackToDocumentId() {
        assertThat(RetrievalService.sourceId(new Document("id-1", "text", Map.of("source_id", "doc:x")))).isEqualTo("doc:x");
        assertThat(RetrievalService.sourceId(new Document("id-2", "text", Map.of()))).isEqualTo("id-2");
    }
}
