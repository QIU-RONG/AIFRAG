# Stage 1: Build Spring Boot fat JAR with cached Maven dependencies
FROM maven:3.9-eclipse-temurin-21 AS builder
WORKDIR /build

COPY pom.xml .
RUN mvn -B -q dependency:go-offline || true

COPY src ./src
RUN mvn -B -DskipTests package && cp target/aifrag-backend-*.jar /build/app.jar

# Stage 2: Minimal non-root JRE 21 runtime
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

RUN apk add --no-cache curl \
    && addgroup -S aifrag \
    && adduser -S -G aifrag aifrag \
    && mkdir -p /app/data/files /app/data/tomcat /app/data/tmp \
    && chown -R aifrag:aifrag /app

COPY --from=builder --chown=aifrag:aifrag /build/app.jar /app/app.jar

USER aifrag

ENV SERVER_PORT=8080 \
    KB_STORAGE_ROOT=/app/data/files \
    KB_TOMCAT_BASEDIR=/app/data/tomcat \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -Djava.awt.headless=true -Djava.io.tmpdir=/app/data/tmp"

EXPOSE 8080

HEALTHCHECK --interval=10s --timeout=3s --start-period=30s --retries=6 \
    CMD curl -fsS http://127.0.0.1:8080/actuator/health || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
