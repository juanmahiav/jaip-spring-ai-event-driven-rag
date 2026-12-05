package com.beanvisionary.eval;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class MetricsTest {

    private final List<String> ranked = List.of("doc:a", "doc:b", "doc:c", "doc:d");

    @Test
    void rankMetrics() {
        assertThat(Metrics.hitAt1(ranked, List.of("doc:a"))).isEqualTo(1);
        assertThat(Metrics.hitAt1(ranked, List.of("doc:c"))).isEqualTo(0);
        assertThat(Metrics.hitAtK(ranked, List.of("doc:c"), 4)).isEqualTo(1);
        assertThat(Metrics.hitAtK(ranked, List.of("doc:c"), 2)).isEqualTo(0);
        assertThat(Metrics.recallAtK(ranked, List.of("doc:b", "doc:x"), 4)).isEqualTo(0.5);
        assertThat(Metrics.reciprocalRank(ranked, List.of("doc:c", "doc:d"), 4)).isCloseTo(1.0 / 3, within(1e-9));
        assertThat(Metrics.reciprocalRank(ranked, List.of("doc:x"), 4)).isZero();
    }

    @Test
    void factRecallIsCaseAndAccentInsensitiveWithAlternatives() {
        String answer = "El pedido está PENDIENTE; el CFO lo aprobó en 30 días.";

        assertThat(Metrics.factRecall(answer, List.of("pending|pendiente", "cfo", "30"))).isEqualTo(1.0);
        assertThat(Metrics.factRecall(answer, List.of("30", "45"))).isEqualTo(0.5);
    }

    @Test
    void abstentionHeuristic() {
        assertThat(Metrics.abstains("I don't know who the CEO is.")).isTrue();
        assertThat(Metrics.abstains("No tengo información sobre una tienda en Madrid.")).isTrue();
        assertThat(Metrics.abstains("Refunds are possible within 30 days.")).isFalse();
        assertThat(Metrics.abstains("No sé.")).isTrue();
        assertThat(Metrics.abstains("No, no se puede cancelar un pedido enviado.")).isFalse();
    }

    @Test
    void bestThresholdSeparatesRelevantFromUnanswerable() {
        double[] t = Metrics.bestThreshold(List.of(0.81, 0.77, 0.69), List.of(0.52, 0.48));

        assertThat(t[0]).isEqualTo(0.69);
        assertThat(t[1]).isEqualTo(1.0);
    }

    @Test
    void aRetrievalMissIsWrongAtEveryThreshold() {
        java.util.List<Double> relevant = new java.util.ArrayList<>(List.of(0.81, 0.77));
        relevant.add(null);   // relevant document not in the top k

        double[] t = Metrics.bestThreshold(relevant, List.of(0.52, 0.48));

        assertThat(t[0]).isEqualTo(0.77);
        assertThat(t[1]).isEqualTo(0.8);   // 4 of 5: the miss can never be counted as correct
        assertThat(Metrics.bestThreshold(java.util.Collections.singletonList(null), List.of())[1]).isZero();
    }

    @Test
    void datasetReferencesOnlyExistingDocuments() {
        Dataset dataset = Dataset.load(Path.of("../knowledge-base/documents.json"), Path.of("../eval/questions.json"),
                JsonMapper.builder().build());

        assertThat(dataset.danglingReferences()).isEmpty();
        assertThat(dataset.questions()).extracting(Dataset.Question::id).doesNotHaveDuplicates();
        assertThat(dataset.questions().stream().filter(q -> !q.answerable())).isNotEmpty();
    }
}
