package com.beanvisionary.eval;

import java.text.Normalizer;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Pure metric functions, unit tested in CI. */
public final class Metrics {

    private Metrics() {
    }

    /** 1 if the top-ranked document is relevant. */
    public static double hitAt1(List<String> ranked, Collection<String> relevant) {
        return !ranked.isEmpty() && relevant.contains(ranked.getFirst()) ? 1 : 0;
    }

    /** 1 if any of the first k documents is relevant. */
    public static double hitAtK(List<String> ranked, Collection<String> relevant, int k) {
        return ranked.stream().limit(k).anyMatch(relevant::contains) ? 1 : 0;
    }

    /** Fraction of the relevant documents found in the first k. */
    public static double recallAtK(List<String> ranked, Collection<String> relevant, int k) {
        if (relevant.isEmpty()) {
            return 0;
        }
        long found = ranked.stream().limit(k).distinct().filter(relevant::contains).count();
        return (double) found / relevant.size();
    }

    /** Reciprocal rank of the first relevant document in the first k, 0 if none. */
    public static double reciprocalRank(List<String> ranked, Collection<String> relevant, int k) {
        for (int i = 0; i < Math.min(k, ranked.size()); i++) {
            if (relevant.contains(ranked.get(i))) {
                return 1.0 / (i + 1);
            }
        }
        return 0;
    }

    /** Fraction of expected facts present in the answer; a fact {@code a|b} matches if either alternative does. */
    public static double factRecall(String answer, List<String> facts) {
        if (facts.isEmpty()) {
            return 1;
        }
        String normalized = normalize(answer);
        long found = facts.stream()
                .filter(f -> java.util.Arrays.stream(f.split("\\|")).map(Metrics::normalize).anyMatch(normalized::contains))
                .count();
        return (double) found / facts.size();
    }

    private static final Pattern ABSTENTION = Pattern.compile(
            "(don't know|do not know|not sure|no information|not mentioned|not in the (provided )?(context|documents)"
                    + "|cannot find|could not find|couldn't find|not available in|don't have (that|this|any) information"
                    + "|no tengo|no dispongo|no hay informacion|no encuentro|desconozco|no aparece|no se menciona"
                    + "|no esta disponible|no cuento con|can't help with|cannot help with|no puedo ayudar)");

    /** "no sé" (I don't know) must keep its accent: "no se puede" is a normal answer. */
    private static final Pattern NO_SE = Pattern.compile("(?<!\\p{L})no sé(?!\\p{L})");

    /** Heuristic: the answer says that the information is not available. */
    public static boolean abstains(String answer) {
        String text = answer == null ? "" : answer;
        return ABSTENTION.matcher(normalize(text)).find()
                || NO_SE.matcher(Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)).find();
    }

    static String normalize(String text) {
        String decomposed = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return decomposed.toLowerCase(Locale.ROOT).replace('’', '\'').replaceAll("\\s+", " ");
    }

    /**
     * Picks the similarity threshold that best separates answerable questions (their relevant document should pass)
     * from unanswerable ones (nothing should pass), among the observed scores.
     *
     * @param relevantTopScores     score of the first relevant document of each answerable question, or {@code null}
     *                              when no relevant document was retrieved: such a miss is wrong at every threshold
     * @param unanswerableTopScores score of the top document of each unanswerable question
     * @return {threshold, accuracy}
     */
    public static double[] bestThreshold(List<Double> relevantTopScores, List<Double> unanswerableTopScores) {
        double bestT = 0;
        double bestAcc = -1;
        List<Double> candidates = new java.util.ArrayList<>(relevantTopScores.stream().filter(Objects::nonNull).toList());
        candidates.addAll(unanswerableTopScores);
        if (candidates.isEmpty()) {
            return new double[]{0, 0};
        }
        for (double t : candidates) {
            long ok = relevantTopScores.stream().filter(s -> s != null && s >= t).count()
                    + unanswerableTopScores.stream().filter(s -> s < t).count();
            double acc = (double) ok / (relevantTopScores.size() + unanswerableTopScores.size());
            if (acc > bestAcc) {
                bestAcc = acc;
                bestT = t;
            }
        }
        return new double[]{bestT, bestAcc};
    }
}
