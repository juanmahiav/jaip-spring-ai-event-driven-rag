package com.beanvisionary.vector;

import com.beanvisionary.vector.support.HashingEmbeddingModel;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.qdrant.QdrantContainer;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Ingestion and search against a real Qdrant (Testcontainers) with deterministic embeddings. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.ai.model.embedding=none", "spring.ai.vectorstore.qdrant.collection-name=it_vectors"})
class VectorServiceIntegrationTest {

    @Container
    @ServiceConnection
    static QdrantContainer qdrant = new QdrantContainer("qdrant/qdrant:v1.18.2");

    @TestConfiguration
    static class TestEmbeddings {
        @Bean
        EmbeddingModel embeddingModel() {
            return new HashingEmbeddingModel();
        }
    }

    @LocalServerPort
    int port;

    @Test
    void upsertIsIdempotentPerSourceIdAndSearchReturnsSourceIds() {
        RestClient http = RestClient.create("http://localhost:" + port);
        http.post().uri("/vectors/upsert").contentType(MediaType.APPLICATION_JSON).body("""
                [{"id":"doc:refund","text":"Refund policy: full refund within 30 days of delivery."},
                 {"id":"doc:shipping","text":"Shipping policy: standard shipping takes 3 to 5 business days."}]
                """).retrieve().toBodilessEntity();
        // Same id again with new text: replaces the point instead of adding a third one.
        VectorController.UpsertResult second = http.post().uri("/vectors/upsert").contentType(MediaType.APPLICATION_JSON)
                .body("""
                        [{"id":"doc:refund","text":"Refund policy: full refund within 45 days of delivery.","metadata":{"version":2}}]
                        """).retrieve().body(VectorController.UpsertResult.class);

        List<VectorController.SearchHit> hits = http.get().uri("/vectors/search?q={q}&k=10", "refund policy days")
                .retrieve().body(new ParameterizedTypeReference<>() {});

        assertThat(second.ids()).containsExactly("doc:refund");
        assertThat(hits).hasSize(2);
        assertThat(hits.getFirst().id()).isEqualTo("doc:refund");
        assertThat(hits.getFirst().text()).contains("45 days");
        assertThat(hits.getFirst().metadata()).containsEntry("source_id", "doc:refund");
    }
}
