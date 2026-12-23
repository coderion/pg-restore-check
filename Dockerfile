# syntax=docker/dockerfile:1
FROM maven:3-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package

# age is built here with the current Go release: the distribution package lags behind on security fixes of the
# Go standard library. Cross-compiled on the build platform, so that arm64 does not need emulation.
FROM --platform=$BUILDPLATFORM golang:1 AS age
ARG AGE_VERSION=v1.4.0
ARG TARGETOS
ARG TARGETARCH
WORKDIR /src
RUN go mod init age-build \
    && go get "filippo.io/age@${AGE_VERSION}" golang.org/x/crypto@latest \
    && CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH go build -mod=mod -trimpath -ldflags="-s -w" -o /out/ \
        filippo.io/age/cmd/age filippo.io/age/cmd/age-keygen

FROM eclipse-temurin:21-jre
# pebble, the service manager of the base image, is not used (the entrypoint is java) and has known vulnerabilities.
# Scanners may still list it, because the file stays in the layer of the base image.
RUN rm -f /usr/bin/pebble
# age decrypts backups that were encrypted before they were stored (source.decryption in the configuration)
COPY --from=age /out/ /usr/bin/
COPY --from=build /src/target/pg-restore-check-*.jar /opt/pg-restore-check/app.jar
WORKDIR /opt/pg-restore-check
# The tool talks to the Docker API (mount /var/run/docker.sock, see README for the security implications)
# and writes reports to /reports. Pass configuration with SPRING_CONFIG_ADDITIONAL_LOCATION or PG_RESTORE_CHECK_* env vars.
ENV PG_RESTORE_CHECK_REPORT_DIR=/reports
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/pg-restore-check/app.jar"]
