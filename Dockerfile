# syntax=docker/dockerfile:1
FROM maven:3-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package

FROM eclipse-temurin:21-jre
# age decrypts backups that were encrypted before they were stored (source.decryption in the configuration)
RUN apt-get update \
    && apt-get install -y --no-install-recommends age \
    && rm -rf /var/lib/apt/lists/*
COPY --from=build /src/target/pg-restore-check-*.jar /opt/pg-restore-check/app.jar
WORKDIR /opt/pg-restore-check
# The tool talks to the Docker API (mount /var/run/docker.sock, see README for the security implications)
# and writes reports to /reports. Pass configuration with SPRING_CONFIG_ADDITIONAL_LOCATION or PG_RESTORE_CHECK_* env vars.
ENV PG_RESTORE_CHECK_REPORT_DIR=/reports
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/pg-restore-check/app.jar"]
