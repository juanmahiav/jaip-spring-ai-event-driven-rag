# syntax=docker/dockerfile:1
# Build context: repository root (docker build -f vector-service/Dockerfile .)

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
COPY vector-service/src vector-service/src
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    ./mvnw -B -q -DskipTests -pl vector-service -am package \
 && cp vector-service/target/vector-service-*.jar app.jar \
 && java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --no-create-home app
WORKDIR /app
COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./
USER app
EXPOSE 8081
# The heap takes 60% of the container memory limit (mem_limit in docker/compose.yml); the rest is for metaspace,
# threads and buffers, so the JVM reports OutOfMemoryError instead of being killed by the limit.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60"
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=10 \
  CMD curl -fsS http://localhost:8081/actuator/health/readiness || exit 1
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
