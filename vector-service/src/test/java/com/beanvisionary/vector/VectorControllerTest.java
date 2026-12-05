package com.beanvisionary.vector;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VectorControllerTest {

    @Test
    void sameSourceIdAlwaysMapsToTheSamePointId() {
        Document first = VectorController.toDocument(new VectorController.DocumentInput("doc:1", "a", null));
        Document second = VectorController.toDocument(new VectorController.DocumentInput("doc:1", "b", Map.of("lang", "en")));

        assertThat(first.getId()).isEqualTo(second.getId());
        assertThat(second.getMetadata()).containsEntry("source_id", "doc:1").containsEntry("lang", "en");
    }

    @Test
    void missingIdGetsARandomOne() {
        Document document = VectorController.toDocument(new VectorController.DocumentInput(null, "text", null));

        assertThat(document.getMetadata().get("source_id")).isNotNull();
    }

    @Test
    void textIsRequired() {
        assertThatThrownBy(() -> VectorController.toDocument(new VectorController.DocumentInput("doc:1", " ", null)))
                .isInstanceOf(ResponseStatusException.class);
    }
}
