# syntax=docker/dockerfile:1

# Etapas:
#   deps    -> base comun: wrapper de Maven y pom.xml
#   test    -> ./mvnw verify completo (formato, pruebas unitarias, cobertura). Uso: docker build --target test .
#   build   -> empaqueta el jar sin pruebas, para levantar rapido
#   runtime -> imagen final (etapa por defecto)
# "test" no es ancestro de "runtime": docker compose up --build nunca ejecuta las pruebas.

FROM eclipse-temurin:27-jdk-alpine AS deps
WORKDIR /workspace
COPY mvnw pom.xml ./
COPY .mvn/ .mvn/
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp -q --version

FROM deps AS test
COPY src/ src/
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp verify

FROM deps AS build
COPY src/ src/
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -ntp -q -DskipTests -Dspotless.check.skip=true -Djacoco.skip=true package

FROM eclipse-temurin:27-jre-alpine AS runtime
RUN addgroup -S app && adduser -S -G app -u 10001 app
WORKDIR /app
COPY --from=build --chown=app:app /workspace/target/ms-transfer-limits.jar app.jar
USER app
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0"
HEALTHCHECK --interval=5s --timeout=3s --start-period=30s --retries=12 \
    CMD wget -q --spider http://localhost:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
