# ── Stage 1: Build ────────────────────────────────────────────────────────────
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app

# Copy POMs first so the dependency layer is cached independently of source
COPY pom.xml .
COPY account-service/pom.xml account-service/pom.xml
RUN mvn dependency:go-offline -pl account-service -am -q

# Build the JAR (tests are run separately via CI)
COPY account-service/src account-service/src
RUN mvn package -pl account-service -am -DskipTests -q

# ── Stage 2: Runtime ──────────────────────────────────────────────────────────
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

# curl is used by the Docker Compose health-check
RUN apk add --no-cache curl

# Persistent data directory for the H2 file-based database
RUN mkdir -p /app/data

COPY --from=build /app/account-service/target/account-service-*.jar app.jar

EXPOSE 8001

# Use /dev/./urandom to avoid SecureRandom blocking on Linux containers
ENTRYPOINT ["java", "-Djava.security.egd=file:/dev/./urandom", "-jar", "app.jar"]
