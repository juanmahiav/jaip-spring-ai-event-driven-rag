package com.beanvisionary.eval;

import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Offline RAG evaluation. Needs Ollama (with the configured models pulled) and Qdrant, e.g. the compose stack:
 * {@code eval/run-eval.sh}.
 */
@SpringBootApplication
@EnableConfigurationProperties(EvalProperties.class)
public class RagEvalApplication {

    public static void main(String[] args) {
        System.exit(SpringApplication.exit(SpringApplication.run(RagEvalApplication.class, args)));
    }

    @Bean
    QdrantClient qdrantClient(EvalProperties props) {
        return new QdrantClient(QdrantGrpcClient.newBuilder(props.qdrantHost(), props.qdrantPort(), false).build());
    }

    /** Raw results written next to each report: the run plus when and where it ran. */
    public record StoredRun(String startedAt, Map<String, String> environment, EvalRunner.Run run) {
    }

    @Bean
    CommandLineRunner evaluate(EvalRunner runner, EvalProperties props, JsonMapper json,
                               @Value("${spring.ai.ollama.base-url}") String ollamaUrl) {
        return args -> {
            if (props.renderFrom() != null && !props.renderFrom().isBlank()) {
                render(props, json, ollamaUrl);
                return;
            }
            ZonedDateTime now = ZonedDateTime.now();
            EvalRunner.Run run = runner.run();
            Map<String, String> environment = new LinkedHashMap<>();
            environment.put("Model runtime", "Ollama " + ollamaVersion(ollamaUrl));
            environment.put("Vector store", "Qdrant (one collection per variant)");
            String markdown = ReportWriter.markdown(run, now, environment);
            Path dir = Path.of(props.outputDir());
            Files.createDirectories(dir);
            String stamp = now.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
            Files.writeString(dir.resolve("rag-eval-" + stamp + ".md"), markdown);
            Files.writeString(dir.resolve("rag-eval-" + stamp + ".json"), json.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(new StoredRun(now.toString(), environment, run)));
            Files.writeString(dir.resolve("latest.md"), markdown);
            System.out.println(markdown);
        };
    }

    /**
     * Re-renders the report of a previous run from its raw results, e.g. after fixing a metric, so the figures are
     * recomputed from exactly the same retrievals and answers.
     */
    private static void render(EvalProperties props, JsonMapper json, String ollamaUrl) throws java.io.IOException {
        Path from = Path.of(props.renderFrom());
        JsonNode node = json.readTree(Files.readString(from));
        StoredRun stored;
        if (node.has("run")) {
            stored = json.treeToValue(node, StoredRun.class);
        } else {
            // Raw results written before StoredRun existed: the run time is in the file name.
            String stamp = from.getFileName().toString().replaceAll("^rag-eval-|\\.json$", "");
            ZonedDateTime startedAt = LocalDateTime.parse(stamp, DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
                    .atZone(ZoneId.systemDefault());
            Map<String, String> environment = new LinkedHashMap<>();
            environment.put("Model runtime", "Ollama " + ollamaVersion(ollamaUrl));
            environment.put("Vector store", "Qdrant (one collection per variant)");
            stored = new StoredRun(startedAt.toString(), environment, json.treeToValue(node, EvalRunner.Run.class));
        }
        Map<String, String> environment = new LinkedHashMap<>(stored.environment());
        environment.put("Re-rendered", LocalDate.now() + " from `" + from.getFileName() + "` with the current metrics");
        String markdown = ReportWriter.markdown(stored.run(), ZonedDateTime.parse(stored.startedAt()), environment);
        Path to = props.renderTo() != null && !props.renderTo().isBlank()
                ? Path.of(props.renderTo())
                : from.resolveSibling(from.getFileName().toString().replaceAll("\\.json$", ".md"));
        Files.writeString(to, markdown);
        System.out.println("Report written to " + to);
    }

    @SuppressWarnings("unchecked")
    private static String ollamaVersion(String baseUrl) {
        try {
            Map<String, Object> body = RestClient.create(baseUrl).get().uri("/api/version").retrieve().body(Map.class);
            return body == null ? "" : String.valueOf(body.get("version"));
        } catch (RuntimeException e) {
            return "(version unavailable)";
        }
    }
}
