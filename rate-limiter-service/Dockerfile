# syntax=docker/dockerfile:1
#
# Build context is the REPO ROOT (see docker-compose.yml), not this folder,
# because the service needs the rate-limiter-core module next to it.

# ---------- Stage 1: build the jar ----------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY . .
# -pl rate-limiter-service -am : build the service AND the modules it depends on (core).
# -DskipTests                  : the core tests need a running Redis, which does not exist inside this build.
# The cache mount keeps downloaded Maven libraries between builds, so only the first build is slow.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -q -B -pl rate-limiter-service -am package -DskipTests

# ---------- Stage 2: small runtime image ----------
FROM eclipse-temurin:21-jre
# curl is only here for the docker-compose health check.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
# The boot jar. The *.jar.original file made by the repackage step does not match this pattern.
COPY --from=build /build/rate-limiter-service/target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]