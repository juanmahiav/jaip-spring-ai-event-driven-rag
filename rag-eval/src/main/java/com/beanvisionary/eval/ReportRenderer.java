package com.beanvisionary.eval;

import com.beanvisionary.eval.RagEvalApplication.StoredRun;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Re-renders the report of a previous run from its raw results ({@code rag-eval-*.json}), e.g. after fixing a
 * metric, so the figures are recomputed from exactly the same retrievals and answers. It reads only the file: no
 * Ollama or Qdrant call, and the environment shown is the one recorded with the run.
 */
final class ReportRenderer {

    static final String NOT_RECORDED = "not recorded (raw results saved before the environment was stored)";
    private static final Pattern LEGACY_NAME = Pattern.compile("(?i)rag-eval-(\\d{8}-\\d{4})\\.json");

    private ReportRenderer() {
    }

    /**
     * Renders {@code from} into {@code to}, or next to it with the {@code .md} extension when {@code to} is null.
     *
     * @return the file written
     * @throws IllegalArgumentException if the output would be the input file
     */
    static Path render(JsonMapper json, Path from, Path to) throws IOException {
        Path target = to != null ? to : defaultOutput(from);
        if (from.toAbsolutePath().normalize().equals(target.toAbsolutePath().normalize())
                || Files.exists(target) && Files.isSameFile(from, target)) {
            throw new IllegalArgumentException("The report would overwrite its raw results: " + from);
        }
        StoredRun stored = read(json, from);
        Map<String, String> environment = new LinkedHashMap<>(stored.environment());
        environment.put("Re-rendered", LocalDate.now() + " from `" + from.getFileName() + "` with the current metrics");
        String markdown = ReportWriter.markdown(stored.run(), ZonedDateTime.parse(stored.startedAt()), environment);
        Files.writeString(target, markdown);
        return target;
    }

    /** {@code run.json} or {@code run.JSON} becomes {@code run.md}; any other name gets {@code .md} appended. */
    static Path defaultOutput(Path from) {
        String name = from.getFileName().toString();
        String base = name.toLowerCase(Locale.ROOT).endsWith(".json") ? name.substring(0, name.length() - 5) : name;
        return from.resolveSibling(base + ".md");
    }

    static StoredRun read(JsonMapper json, Path from) throws IOException {
        JsonNode node = json.readTree(Files.readString(from));
        if (node.has("run")) {
            return json.treeToValue(node, StoredRun.class);
        }
        // Raw results written before StoredRun existed: the run time is in the file name, the environment is unknown.
        Matcher name = LEGACY_NAME.matcher(from.getFileName().toString());
        if (!name.matches()) {
            throw new IllegalArgumentException("Raw results without a stored run time must keep their original name "
                    + "rag-eval-yyyyMMdd-HHmm.json: " + from);
        }
        ZonedDateTime startedAt = LocalDateTime.parse(name.group(1), DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
                .atZone(ZoneId.systemDefault());
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("Model runtime", NOT_RECORDED);
        environment.put("Vector store", NOT_RECORDED);
        return new StoredRun(startedAt.toString(), environment, json.treeToValue(node, EvalRunner.Run.class));
    }
}
