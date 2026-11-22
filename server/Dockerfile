# syntax=docker/dockerfile:1

FROM gradle:8.7-jdk21 AS build
WORKDIR /src

# The server module uses the root Gradle configuration. Copy only what the build
# needs; the included Android/desktop projects are created as empty directories so
# Gradle can evaluate settings without an Android SDK.
COPY settings.gradle.kts build.gradle.kts gradle.properties gradlew ./
COPY gradle ./gradle
COPY server/build.gradle.kts ./server/build.gradle.kts
COPY server/src ./server/src
RUN mkdir -p app core desktop

RUN ./gradlew --no-daemon :server:installDist

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --home-dir /app --shell /usr/sbin/nologin delify \
    && mkdir -p /app /data \
    && chown -R delify:delify /app /data

WORKDIR /app
COPY --from=build --chown=delify:delify /src/server/build/install/server/ ./

USER delify
ENV SYNC_DATA_DIR=/data
ENV PORT=8787
EXPOSE 8787
VOLUME ["/data"]

ENTRYPOINT ["/app/bin/server"]
