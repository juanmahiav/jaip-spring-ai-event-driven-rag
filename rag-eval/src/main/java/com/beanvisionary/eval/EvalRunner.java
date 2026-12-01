package com.beanvisionary.eval;

import com.beanvisionary.common.PromptTemplates;
import com.beanvisionary.eval.Dataset.Question;
import com.beanvisionary.eval.EvalProperties.Variant;
import io.qdrant.client.QdrantClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaEmbeddingOptions;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Indexes the corpus once per embedding variant, runs every question and computes retrieval and answer metrics. */
@Component
@Lazy
public class EvalRunner {

    private static final Logger log = LoggerFactory.getLogger(EvalRunner.class);

    private final EvalProperties props;
    private final OllamaApi ollamaApi;
    private final QdrantClient qdrant;
    private final ChatClient chatClient;
    private final JsonMapper json;
    private final String chatModel;

    public EvalRunner(EvalProperties props, OllamaApi ollamaApi, QdrantClient qdrant, ChatClient.Builder chatClient,
                      JsonMapper json, @Value("${spring.ai.ollama.chat.model}") String chatModel) {
        this.props = props;
        this.ollamaApi = ollamaApi;
        this.qdrant = qdrant;
        this.chatClient = chatClient.build();
        this.json = json;
        this.chatModel = chatModel;
    }

    public record Retrieved(String questionId, List<String> ranked, List<Double> scores, long latencyMs) {
    }

    public record VariantResult(Variant variant, long indexMs, List<Retrieved> retrieved) {
    }

    public record AnswerResult(String questionId, String answer, List<String> sources, double factRecall,
                               boolean abstained, long latencyMs) {
    }

    public record Run(Dataset dataset, int topK, String chatModel, List<VariantResult> variants,
                      String answerVariant, double answerThreshold, List<AnswerResult> answers) {
    }

    public Run run() {
        Dataset dataset = Dataset.load(Path.of(props.corpus()), Path.of(props.questions()), json);
        if (!dataset.danglingReferences().isEmpty()) {
            throw new IllegalStateException("Questions reference unknown documents: " + dataset.danglingReferences());
        }
        List<VariantResult> results = new ArrayList<>();
        Map<String, QdrantVectorStore> stores = new LinkedHashMap<>();
        for (Variant variant : props.variants()) {
            log.info("Evaluating {}", variant.name());
            QdrantVectorStore store = store(variant);
            stores.put(variant.name(), store);
            long t0 = System.nanoTime();
            store.add(dataset.documents().stream()
                    .map(d -> new Document(UUID.nameUUIDFromBytes(d.id().getBytes(StandardCharsets.UTF_8)).toString(),
                            variant.documentPrefix() + d.text(), Map.of("source_id", d.id())))
                    .toList());
            long indexMs = (System.nanoTime() - t0) / 1_000_000;
            List<Retrieved> retrieved = new ArrayList<>();
            for (Question q : dataset.questions()) {
                long start = System.nanoTime();
                List<Document> hits = store.similaritySearch(SearchRequest.builder()
                        .query(variant.queryPrefix() + q.question()).topK(props.topK()).build());
                retrieved.add(new Retrieved(q.id(), hits.stream().map(EvalRunner::sourceId).toList(),
                        hits.stream().map(h -> h.getScore() == null ? 0.0 : h.getScore()).toList(),
                        (System.nanoTime() - start) / 1_000_000));
            }
            results.add(new VariantResult(variant, indexMs, retrieved));
        }

        List<AnswerResult> answers = List.of();
        EvalProperties.Answers answerConfig = props.answers();
        if (answerConfig != null && answerConfig.enabled()) {
            Variant variant = props.variants().stream().filter(v -> v.name().equals(answerConfig.variant()))
                    .findFirst().orElseThrow(() -> new IllegalStateException("Unknown answer variant " + answerConfig.variant()));
            answers = answers(dataset, variant, stores.get(variant.name()), answerConfig.similarityThreshold());
        }
        stores.keySet().forEach(this::deleteCollection);
        return new Run(dataset, props.topK(), chatModel, results,
                answerConfig == null ? null : answerConfig.variant(),
                answerConfig == null ? 0 : answerConfig.similarityThreshold(), answers);
    }

    /** Same retrieval parameters and prompt template as ai-service, without tools. */
    private List<AnswerResult> answers(Dataset dataset, Variant variant, QdrantVectorStore store, double threshold) {
        Map<String, String> texts = dataset.documents().stream()
                .collect(Collectors.toMap(Dataset.CorpusDocument::id, Dataset.CorpusDocument::text));
        List<AnswerResult> answers = new ArrayList<>();
        for (Question q : dataset.questions()) {
            log.info("Answering {}", q.id());
            List<Document> hits = store.similaritySearch(SearchRequest.builder()
                    .query(variant.queryPrefix() + q.question()).topK(props.topK()).similarityThreshold(threshold).build());
            List<String> sources = hits.stream().map(EvalRunner::sourceId).distinct().toList();
            String context = sources.isEmpty() ? "(no relevant documents found)"
                    : sources.stream().map(id -> "[" + id + "] " + texts.get(id)).collect(Collectors.joining("\n\n"));
            long start = System.nanoTime();
            String answer;
            try {
                answer = chatClient.prompt().system(PromptTemplates.ANSWER_SYSTEM.formatted(context))
                        .user(q.question()).call().content();
            } catch (RuntimeException e) {
                answer = "ERROR: " + e;
            }
            long latencyMs = (System.nanoTime() - start) / 1_000_000;
            answers.add(new AnswerResult(q.id(), answer, sources, Metrics.factRecall(answer, q.facts()),
                    Metrics.abstains(answer), latencyMs));
        }
        return answers;
    }

    private static String collection(String variantName) {
        return "eval_" + variantName.toLowerCase().replaceAll("[^a-z0-9]+", "_");
    }

    private void deleteCollection(String variantName) {
        try {
            qdrant.deleteCollectionAsync(collection(variantName)).get();
        } catch (Exception ignored) {
            // collection did not exist
        }
    }

    private QdrantVectorStore store(Variant variant) {
        String collection = collection(variant.name());
        deleteCollection(variant.name());
        OllamaEmbeddingModel embeddingModel = OllamaEmbeddingModel.builder()
                .ollamaApi(ollamaApi)
                .options(OllamaEmbeddingOptions.builder().model(variant.model()).build())
                .build();
        QdrantVectorStore store = QdrantVectorStore.builder(qdrant, embeddingModel)
                .collectionName(collection)
                .initializeSchema(true)
                .build();
        try {
            store.afterPropertiesSet();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot create collection " + collection, e);
        }
        return store;
    }

    private static String sourceId(Document d) {
        Object id = d.getMetadata().get("source_id");
        return id == null ? d.getId() : id.toString();
    }
}
