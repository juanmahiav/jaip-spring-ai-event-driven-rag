package com.beanvisionary.eval;

import com.beanvisionary.eval.Dataset.Question;
import com.beanvisionary.eval.EvalRunner.AnswerResult;
import com.beanvisionary.eval.EvalRunner.Retrieved;
import com.beanvisionary.eval.EvalRunner.Run;
import com.beanvisionary.eval.EvalRunner.VariantResult;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

/** Renders an evaluation run as Markdown. */
public final class ReportWriter {

    private ReportWriter() {
    }

    /** Aggregated retrieval metrics of one variant. */
    /**
     * Aggregated retrieval metrics of one variant. {@code misses} counts answerable questions whose relevant document
     * is not in the top k; they are excluded from {@code meanRelevantScore} and count as wrong in the calibration.
     */
    public record Summary(String name, String model, boolean prefixed, double hit1, double hitK, double recallK,
                          double mrr, double hit1En, double hit1Es, int misses, double threshold,
                          double thresholdAccuracy, double meanRelevantScore, double meanUnanswerableScore,
                          long p50LatencyMs, long indexMs) {
    }

    public static List<Summary> summarise(Run run) {
        Map<String, Question> questions = run.dataset().questions().stream()
                .collect(Collectors.toMap(Question::id, q -> q));
        List<Summary> summaries = new ArrayList<>();
        for (VariantResult v : run.variants()) {
            List<Retrieved> answerable = v.retrieved().stream().filter(r -> questions.get(r.questionId()).answerable()).toList();
            int k = run.topK();
            ToDoubleFunction<Predicate<Retrieved>> hit1 = filter -> mean(answerable.stream().filter(filter)
                    .mapToDouble(r -> Metrics.hitAt1(r.ranked(), questions.get(r.questionId()).relevant())).boxed().toList());
            // null = relevant document not retrieved in the top k (a miss, never a numeric score)
            List<Double> relevantTop = answerable.stream().map(r -> {
                int i = firstRelevant(r, questions.get(r.questionId()).relevant());
                return i < 0 ? null : r.scores().get(i);
            }).toList();
            List<Double> relevantHits = relevantTop.stream().filter(java.util.Objects::nonNull).toList();
            List<Double> unanswerableTop = v.retrieved().stream().filter(r -> !questions.get(r.questionId()).answerable())
                    .map(r -> r.scores().isEmpty() ? 0.0 : r.scores().getFirst()).toList();
            double[] threshold = Metrics.bestThreshold(relevantTop, unanswerableTop);
            List<Long> latencies = v.retrieved().stream().map(Retrieved::latencyMs).sorted().toList();
            summaries.add(new Summary(v.variant().name(), v.variant().model(), v.variant().prefixed(),
                    hit1.applyAsDouble(r -> true),
                    mean(answerable.stream().map(r -> Metrics.hitAtK(r.ranked(), questions.get(r.questionId()).relevant(), k)).toList()),
                    mean(answerable.stream().map(r -> Metrics.recallAtK(r.ranked(), questions.get(r.questionId()).relevant(), k)).toList()),
                    mean(answerable.stream().map(r -> Metrics.reciprocalRank(r.ranked(), questions.get(r.questionId()).relevant(), k)).toList()),
                    hit1.applyAsDouble(r -> "en".equals(questions.get(r.questionId()).lang())),
                    hit1.applyAsDouble(r -> "es".equals(questions.get(r.questionId()).lang())),
                    relevantTop.size() - relevantHits.size(),
                    threshold[0], threshold[1], mean(relevantHits), mean(unanswerableTop),
                    latencies.isEmpty() ? 0 : latencies.get(latencies.size() / 2), v.indexMs()));
        }
        return summaries;
    }

    public static String markdown(Run run, ZonedDateTime when, Map<String, String> environment) {
        Map<String, Question> questions = run.dataset().questions().stream()
                .collect(Collectors.toMap(Question::id, q -> q));
        long answerable = run.dataset().questions().stream().filter(Question::answerable).count();
        long en = run.dataset().questions().stream().filter(q -> q.answerable() && "en".equals(q.lang())).count();
        StringBuilder md = new StringBuilder();
        md.append("# RAG evaluation\n\n");
        md.append("Run: ").append(when.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z"))).append("  \n");
        environment.forEach((k, v) -> md.append(k).append(": ").append(v).append("  \n"));
        md.append("Corpus: ").append(run.dataset().documents().size()).append(" documents (`knowledge-base/documents.json`)  \n");
        md.append("Questions: ").append(run.dataset().questions().size()).append(" (`eval/questions.json`): ")
                .append(answerable).append(" answerable (").append(en).append(" English, ").append(answerable - en)
                .append(" Spanish) and ").append(run.dataset().questions().size() - answerable)
                .append(" that the corpus cannot answer  \n");
        md.append("Top-k: ").append(run.topK()).append("\n\n");

        md.append("## Retrieval\n\n");
        md.append("Metrics over the answerable questions. *Misses* are answerable questions whose relevant document is not ")
                .append("in the top ").append(run.topK()).append("; they are left out of the mean relevant score and count as wrong ")
                .append("at every threshold. *Best threshold* is the similarity cut-off that best separates ")
                .append("answerable questions (relevant document retrieved and above it) from unanswerable ones (nothing above it); ")
                .append("*accuracy* is the share of all questions classified correctly at that cut-off.\n\n");
        md.append("| Variant | Prefixes | Hit@1 | Hit@").append(run.topK()).append(" | Recall@").append(run.topK())
                .append(" | MRR | Hit@1 EN | Hit@1 ES | Misses | Mean score relevant / unanswerable | Best threshold (accuracy) | Query p50 | Indexing |\n");
        md.append("|---|---|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (Summary s : summarise(run)) {
            md.append(String.format(Locale.ROOT, "| %s | %s | %.2f | %.2f | %.2f | %.2f | %.2f | %.2f | %d | %.2f / %.2f | %.2f (%.0f%%) | %d ms | %d ms |%n",
                    s.name(), s.prefixed() ? "yes" : "no", s.hit1(), s.hitK(), s.recallK(), s.mrr(), s.hit1En(), s.hit1Es(),
                    s.misses(), s.meanRelevantScore(), s.meanUnanswerableScore(), s.threshold(), s.thresholdAccuracy() * 100,
                    s.p50LatencyMs(), s.indexMs()));
        }

        md.append("\n### Misses (relevant document not ranked first)\n\n");
        md.append("| Variant | Question | Expected | Ranked |\n|---|---|---|---|\n");
        for (VariantResult v : run.variants()) {
            for (Retrieved r : v.retrieved()) {
                Question q = questions.get(r.questionId());
                if (q.answerable() && Metrics.hitAt1(r.ranked(), q.relevant()) == 0) {
                    md.append("| ").append(v.variant().name()).append(" | ").append(q.id()).append(" ").append(q.question())
                            .append(" | ").append(String.join(", ", q.relevant())).append(" | ")
                            .append(String.join(", ", r.ranked())).append(" |\n");
                }
            }
        }

        if (!run.answers().isEmpty()) {
            List<AnswerResult> answers = run.answers();
            double factRecall = mean(answers.stream().filter(a -> questions.get(a.questionId()).answerable())
                    .map(AnswerResult::factRecall).toList());
            double abstention = mean(answers.stream().filter(a -> !questions.get(a.questionId()).answerable())
                    .map(a -> a.abstained() ? 1.0 : 0.0).toList());
            double falseAbstention = mean(answers.stream().filter(a -> questions.get(a.questionId()).answerable())
                    .map(a -> a.abstained() ? 1.0 : 0.0).toList());
            List<Long> latencies = answers.stream().map(AnswerResult::latencyMs).sorted().toList();
            md.append("\n## Answers\n\n");
            md.append("Chat model `").append(run.chatModel()).append("`, retrieval with *").append(run.answerVariant())
                    .append("*, similarity threshold ").append(run.answerThreshold())
                    .append(", prompt template `").append(com.beanvisionary.common.PromptTemplates.VERSION).append("` (same as ai-service).\n\n");
            md.append(String.format(Locale.ROOT, "| Fact recall (answerable) | Abstains when it should (unanswerable) | Abstains when it should not (answerable) | Answer latency p50 |%n|---|---|---|---|%n| %.2f | %.0f%% | %.0f%% | %d ms |%n",
                    factRecall, abstention * 100, falseAbstention * 100, latencies.get(latencies.size() / 2)));
            md.append("\nFact recall checks that the expected facts (numbers, names) appear in the answer; abstention is detected with a phrase heuristic. Both are approximations of answer quality, not a substitute for human review.\n\n");
            md.append("| Question | Sources | Fact recall | Abstained | Answer |\n|---|---|---|---|---|\n");
            for (AnswerResult a : answers) {
                Question q = questions.get(a.questionId());
                md.append("| ").append(q.id()).append(" ").append(q.question()).append(" | ")
                        .append(String.join(", ", a.sources())).append(" | ")
                        .append(q.answerable() ? String.format(Locale.ROOT, "%.2f", a.factRecall()) : "n/a").append(" | ")
                        .append(a.abstained() ? "yes" : "no").append(" | ")
                        .append(oneLine(a.answer(), 160)).append(" |\n");
            }
        }
        return md.toString();
    }

    private static int firstRelevant(Retrieved r, List<String> relevant) {
        for (int i = 0; i < r.ranked().size(); i++) {
            if (relevant.contains(r.ranked().get(i))) {
                return i;
            }
        }
        return -1;
    }

    private static double mean(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    private static String oneLine(String text, int max) {
        String line = (text == null ? "" : text).replaceAll("\\s+", " ").replace("|", "\\|").trim();
        return line.length() <= max ? line : line.substring(0, max) + "…";
    }
}
