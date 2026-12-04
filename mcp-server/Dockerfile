# syntax=docker/dockerfile:1
# Build context: repository root (docker build -f mcp-server/Dockerfile .)

FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY common/pom.xml common/
COPY ai-service/pom.xml ai-service/
COPY vector-service/pom.xml vector-service/
COPY tool-service/pom.xml tool-service/
COPY edge-gateway/pom.xml edge-gateway/
COPY mcp-server/pom.xml mcp-server/
COPY rag-eval/pom.xml rag-eval/
COPY common/src common/src
COPY mcp-server/src mcp-server/src
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    ./mvnw -B -q -DskipTests -pl mcp-server -am package \
 && cp mcp-server/target/mcp-server-*.jar app.jar \
 && java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:21-jre
# /data holds the campaign store; a new named volume mounted there inherits its owner.
RUN useradd --system --uid 10001 --no-create-home app && mkdir /data && chown app /data
WORKDIR /app
COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./
USER app
EXPOSE 8091
# The heap takes 60% of the container memory limit (mem_limit in docker/compose.yml); the rest is for metaspace,
# threads and buffers, so the JVM reports OutOfMemoryError instead of being killed by the limit.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60"
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=10 \
  CMD curl -fsS http://localhost:8091/actuator/health/readiness || exit 1
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
