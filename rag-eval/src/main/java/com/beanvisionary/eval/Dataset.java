package com.beanvisionary.eval;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** The corpus (same file the stack ingests) and the labelled questions. */
public record Dataset(List<CorpusDocument> documents, List<Question> questions) {

    public record CorpusDocument(String id, String text, Map<String, Object> metadata) {
    }

    /**
     * @param relevant ids of the documents that answer the question; empty for questions the corpus cannot answer
     * @param facts    strings the answer must contain (case and accent insensitive); {@code a|b} accepts either
     */
    public record Question(String id, String lang, String question, List<String> relevant, List<String> facts) {
        public boolean answerable() {
            return !relevant.isEmpty();
        }
    }

    public static Dataset load(Path corpus, Path questions, JsonMapper json) {
        try {
            return new Dataset(
                    json.readValue(Files.readString(corpus), new TypeReference<List<CorpusDocument>>() {}),
                    json.readValue(Files.readString(questions), new TypeReference<List<Question>>() {}));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Cannot read the evaluation dataset", e);
        }
    }

    /** Ids referenced by questions that do not exist in the corpus (must be empty). */
    public Set<String> danglingReferences() {
        Set<String> ids = documents.stream().map(CorpusDocument::id).collect(Collectors.toSet());
        return questions.stream().flatMap(q -> q.relevant().stream()).filter(id -> !ids.contains(id))
                .collect(Collectors.toSet());
    }
}
