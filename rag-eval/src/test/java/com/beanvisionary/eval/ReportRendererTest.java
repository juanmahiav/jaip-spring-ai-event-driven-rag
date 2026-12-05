package com.beanvisionary.eval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReportRendererTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String RUN = """
            {"dataset":{"documents":[],"questions":[]},"topK":4,"chatModel":"gpt-oss:20b","variants":[],
             "answerVariant":null,"answerThreshold":0.45,"answers":[]}""";
    private static final String STORED = """
            {"startedAt":"2026-12-01T09:00-05:00[America/New_York]",
             "environment":{"Model runtime":"Ollama 0.40.18","Vector store":"Qdrant (one collection per variant)"},
             "run":%s}""";

    @TempDir
    Path dir;

    @Test
    void theDefaultOutputNeverReusesTheInputName() {
        assertThat(ReportRenderer.defaultOutput(Path.of("reports/run.JSON"))).isEqualTo(Path.of("reports/run.md"));
        assertThat(ReportRenderer.defaultOutput(Path.of("rag-eval-20261130-0723.json")))
                .isEqualTo(Path.of("rag-eval-20261130-0723.md"));
        assertThat(ReportRenderer.defaultOutput(Path.of("results"))).isEqualTo(Path.of("results.md"));
    }

    @Test
    void anUppercaseExtensionIsRenderedNextToTheInputWithoutTouchingIt() throws Exception {
        String stored = STORED.formatted(RUN);
        Path raw = Files.writeString(dir.resolve("run.JSON"), stored);

        Path report = ReportRenderer.render(JSON, raw, null);

        assertThat(report).isEqualTo(dir.resolve("run.md"));
        assertThat(Files.readString(raw)).isEqualTo(stored);
        assertThat(Files.readString(report)).startsWith("# RAG evaluation");
    }

    @Test
    void oldRawResultsThatLostTheirOriginalNameAreRejected() throws Exception {
        Path raw = Files.writeString(dir.resolve("copy.json"), RUN);

        assertThatThrownBy(() -> ReportRenderer.render(JSON, raw, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("original name");
    }

    @Test
    void anOutputThatIsTheInputIsRejectedBeforeWriting() throws Exception {
        Path raw = Files.writeString(dir.resolve("run.json"), RUN);

        assertThatThrownBy(() -> ReportRenderer.render(JSON, raw, dir.resolve("./run.json")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(Files.readString(raw)).isEqualTo(RUN);
    }

    @Test
    void oldRawResultsReportTheirEnvironmentAsNotRecorded() throws Exception {
        Path raw = Files.writeString(dir.resolve("rag-eval-20261130-0723.json"), RUN);

        String report = Files.readString(ReportRenderer.render(JSON, raw, null));

        assertThat(report).contains("Run: 2026-11-30 07:23")
                .contains("Model runtime: " + ReportRenderer.NOT_RECORDED)
                .doesNotContain("Ollama");
    }

    @Test
    void theRecordedEnvironmentIsKept() throws Exception {
        Path raw = Files.writeString(dir.resolve("rag-eval-20261201-0900.json"), STORED.formatted(RUN));

        String report = Files.readString(ReportRenderer.render(JSON, raw, null));

        assertThat(report).contains("Model runtime: Ollama 0.40.18").contains("Re-rendered: ");
    }
}
