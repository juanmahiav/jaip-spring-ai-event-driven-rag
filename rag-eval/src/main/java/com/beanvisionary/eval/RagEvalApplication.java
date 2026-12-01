package com.beanvisionary.eval;

import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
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

    /** Lazy: render mode works offline and must not open a connection (the client checks the server version). */
    @Bean
    @Lazy
    QdrantClient qdrantClient(EvalProperties props) {
        return new QdrantClient(QdrantGrpcClient.newBuilder(props.qdrantHost(), props.qdrantPort(), false).build());
    }

    /** Raw results written next to each report: the run plus when and where it ran. */
    public record StoredRun(String startedAt, Map<String, String> environment, EvalRunner.Run run) {
    }

    /** The runner (and the Qdrant client it needs) is only created for a fresh evaluation, not in render mode. */
    @Bean
    CommandLineRunner evaluate(ObjectProvider<EvalRunner> runner, EvalProperties props, JsonMapper json,
                               @Value("${spring.ai.ollama.base-url}") String ollamaUrl) {
        return args -> {
            if (props.renderFrom() != null && !props.renderFrom().isBlank()) {
                Path to = props.renderTo() != null && !props.renderTo().isBlank() ? Path.of(props.renderTo()) : null;
                System.out.println("Report written to " + ReportRenderer.render(json, Path.of(props.renderFrom()), to));
                return;
            }
            ZonedDateTime now = ZonedDateTime.now();
            EvalRunner.Run run = runner.getObject().run();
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
