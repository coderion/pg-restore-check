# syntax=docker/dockerfile:1
FROM maven:3-eclipse-temurin-27 AS build
WORKDIR /src
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package

# age is built here with a current Go release: the distribution package lags behind on security fixes of the
# Go standard library. Cross-compiled on the build platform, so that arm64 does not need emulation.
# The versions of Go, age and its modules are fixed (here and in docker/age) and updated by Dependabot.
FROM --platform=$BUILDPLATFORM golang:1.27.5@sha256:3e9fdd830830e9c6005d172aefd8a14aa1fd193c9975c6cb244b7810173f6d1a AS age
ARG TARGETOS
ARG TARGETARCH
# never download another Go than the one of this image
ENV GOTOOLCHAIN=local
WORKDIR /src
COPY docker/age/go.mod docker/age/go.sum ./
RUN CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH go build -trimpath -ldflags="-s -w" -o /out/ \
        filippo.io/age/cmd/age filippo.io/age/cmd/age-keygen
# the licences of everything that is linked into the two programs, Go itself included
RUN go list -deps -f '{{with .Module}}{{if not .Main}}{{.Path}} {{.Dir}}{{end}}{{end}}' \
        filippo.io/age/cmd/age filippo.io/age/cmd/age-keygen > /tmp/modules \
    && sort -u /tmp/modules | while read -r module dir; do \
        mkdir -p "/licenses/$module" && cp "$dir/LICENSE" "/licenses/$module/" || exit 1; \
    done \
    && mkdir -p /licenses/go && cp "$(go env GOROOT)/LICENSE" /licenses/go/

FROM eclipse-temurin:21-jre
# pebble, the service manager of the base image, is not used (the entrypoint is java) and has known vulnerabilities.
# Scanners may still list it, because the file stays in the layer of the base image.
RUN rm -f /usr/bin/pebble
# age decrypts backups that were encrypted before they were stored (source.decryption in the configuration)
COPY --from=age /out/ /usr/bin/
COPY --from=age /licenses/ /usr/share/doc/age/
COPY --from=build /src/target/pg-restore-check-*.jar /opt/pg-restore-check/app.jar
WORKDIR /opt/pg-restore-check
# The tool talks to the Docker API (mount /var/run/docker.sock, see README for the security implications)
# and writes reports to /reports. Pass configuration with SPRING_CONFIG_ADDITIONAL_LOCATION or PG_RESTORE_CHECK_* env vars.
ENV PG_RESTORE_CHECK_REPORT_DIR=/reports
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/pg-restore-check/app.jar"]
