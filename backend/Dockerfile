# syntax=docker/dockerfile:1
# ---------------------------------------------------------------------------
# Sunset Vlogs — backend API image
#   Quarkus fast-jar + ffmpeg, state in /data. No frontend assets included.
# ---------------------------------------------------------------------------

# ---------------------------------------------------------------- API build
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build

# Warm the Maven cache with the pom only, so source edits do not re-download everything.
COPY pom.xml ./
RUN mvn -B -q dependency:go-offline -DskipTests || true

COPY src ./src
# Tests run against the in-memory HSQLDB profile defined in src/test/resources.
RUN mvn -B package

# ------------------------------------------------------------------ runtime
FROM eclipse-temurin:21-jre-alpine

ARG VERSION=1.0.0
LABEL org.opencontainers.image.title="sunset-vlog-backend" \
      org.opencontainers.image.version="${VERSION}"

# ffmpeg/ffprobe power thumbnail extraction and duration probing; curl is used
# by the container health check.
RUN apk add --no-cache ffmpeg curl tzdata \
    && addgroup -g 10001 app \
    && adduser -D -u 10001 -G app app

WORKDIR /app
COPY --from=build /build/target/quarkus-app/ ./

# Data lives on a volume: database, videos, thumbnails, temp files, exports.
RUN mkdir -p /data/videos /data/thumbs /data/exports /data/tmp/uploads \
    && chown -R app:app /data
VOLUME ["/data"]

ENV VLOG_DATA_DIR=/data \
    QUARKUS_HTTP_HOST=0.0.0.0 \
    QUARKUS_HTTP_PORT=8080 \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0"

USER app

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=25s --retries=5 \
    CMD curl -fsS http://127.0.0.1:8080/api/health || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/quarkus-run.jar"]
