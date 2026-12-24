# Copyright 2026 the original author or authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      https://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

ARG MAVEN_OPTS_VALUE="--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED \
  --add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED \
  --add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED \
  --add-opens=jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED \
  --add-opens=jdk.compiler/com.sun.tools.javac.main=ALL-UNNAMED \
  --add-opens=jdk.compiler/com.sun.tools.javac.model=ALL-UNNAMED \
  --add-opens=jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED \
  --add-opens=jdk.compiler/com.sun.tools.javac.processing=ALL-UNNAMED \
  --add-opens=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED \
  --add-opens=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED"

# RPS-2976: a Maven Central mirror for the Maven stages, as `<mirror>` of `central` in
# /root/.m2/settings.xml (the later stages copy /root/.m2 from this one). The CI passes its mirror;
# empty, the default, keeps Maven Central.
ARG MAVEN_MIRROR_URL=

# ─────────────────────────────────────────
# Stage 2: Build libs
#
# RPS-2265: repsy-core is not built here. Its parent, BOM and libraries are released artifacts of
# https://repo.repsy.io/repsy/repsy-maven, which the root pom declares as a repository.
# ─────────────────────────────────────────
FROM eclipse-temurin:25-jdk-alpine AS libs-build

ARG MAVEN_OPTS_VALUE
ENV MAVEN_OPTS="${MAVEN_OPTS_VALUE}"
# RPS-2976: a checksum mismatch of a downloaded artifact fails the build instead of warning; the
# breadth-first collector fetches POMs in parallel (the mirror answers in about 1 s a request).
# RPS-2980: the split local repository keeps what Maven downloads (repository/cached) apart from what
# this build installs (repository/installed), so only the downloads go to the BuildKit cache mount
# below, never an io.repsy artifact of another build.
ENV MAVEN_ARGS="--strict-checksums -Daether.remoteRepositoryFilter.groupId=true -Daether.dependencyCollector.impl=bf -Daether.enhancedLocalRepository.split=true"

RUN apk add --no-cache maven

ARG MAVEN_MIRROR_URL
RUN if [ -n "${MAVEN_MIRROR_URL}" ]; then \
      mkdir -p /root/.m2 && \
      printf '<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0"><mirrors><mirror><id>central</id><mirrorOf>central,maven_central,maven-central,sonatype-maven-org</mirrorOf><url>%s</url></mirror></mirrors></settings>\n' \
        "${MAVEN_MIRROR_URL}" > /root/.m2/settings.xml; \
    fi
# RPS-2976: repsy-maven is asked only for io.repsy.core (MAVEN_ARGS above turns the filter on; the
# later stages copy /root/.m2), so a Central artifact is one request, not a 404 there first.
COPY .mvn/rrf/ /root/.m2/repository/.remoteRepositoryFilters/

WORKDIR /app

COPY config/ ./config/
COPY pom.xml ./pom.xml
COPY libs/pom.xml ./libs/pom.xml
COPY libs/protocol-router/ ./libs/protocol-router/
COPY libs/multiport/ ./libs/multiport/
COPY libs/storage/ ./libs/storage/
COPY libs/scanner-client/ ./libs/scanner-client/
COPY libs/sso/ ./libs/sso/
COPY libs/test-support/ ./libs/test-support/

# RPS-2980: the BuildKit cache mount (id repsy-m2) seeds the downloads of earlier builds, so a rebuilt layer
# fetches only what changed. CI keeps the mount between runs (e2e-pr.yml, e2e-nightly.yml); without it the
# mount starts empty and the build downloads everything, as before. -n keeps what the layers already hold.
RUN --mount=type=cache,id=repsy-m2,target=/m2-cache,sharing=locked \
    mkdir -p /root/.m2/repository/cached && cp -an /m2-cache/. /root/.m2/repository/cached/ && \
    mvn -f ./pom.xml install -N -DskipTests -Dcheckstyle.skip=true -Dfmt.skip=true -B && \
    mvn -f ./libs/pom.xml install -DskipTests -Dcheckstyle.skip=true -Dfmt.skip=true -B

# ─────────────────────────────────────────
# Stage 3: Build repsy-protocols
# ─────────────────────────────────────────
FROM eclipse-temurin:25-jdk-alpine AS protocols-build

ARG MAVEN_OPTS_VALUE
ENV MAVEN_OPTS="${MAVEN_OPTS_VALUE}"
# RPS-2976: a checksum mismatch of a downloaded artifact fails the build instead of warning.
ENV MAVEN_ARGS="--strict-checksums -Daether.remoteRepositoryFilter.groupId=true -Daether.dependencyCollector.impl=bf -Daether.enhancedLocalRepository.split=true"

RUN apk add --no-cache maven

WORKDIR /app

COPY --from=libs-build /root/.m2 /root/.m2

COPY config/ ./config/
COPY pom.xml ./pom.xml
COPY repsy-protocols/ ./repsy-protocols/

RUN --mount=type=cache,id=repsy-m2,target=/m2-cache,sharing=locked \
    mkdir -p /root/.m2/repository/cached && cp -an /m2-cache/. /root/.m2/repository/cached/ && \
    mvn -f ./repsy-protocols/pom.xml install -DskipTests -Dcheckstyle.skip=true -Dfmt.skip=true -B

# ─────────────────────────────────────────
# Stage 4a: OpenAPI generator jar (optional)
# ─────────────────────────────────────────
# Empty by default: the generator CLI then downloads the jar from Maven Central. The release
# workflow replaces this stage with the directory it restored from the actions/cache entry
# (`--build-context openapi-jar=<dir>`), so a release build with a warm cache does not download it.
FROM scratch AS openapi-jar

# ─────────────────────────────────────────
# Stage 4: Build Angular Frontend
# ─────────────────────────────────────────
FROM node:24-alpine AS frontend-build

WORKDIR /app
ENV CI=true

# Keep this pnpm version equal to the one in .github/actions/setup-pnpm/action.yml (the CI
# checks), so the release image and CI run the same pnpm. It is a literal on purpose (SonarCloud
# githubactions:S8543 reads the pin off the line): bump both together, and never use @latest.
# DockerfileTest fails `mvn test` when the two literals differ (RPS-1166).
RUN corepack enable && corepack prepare pnpm@12.29.0 --activate

# openapi-generator-cli shells out to a JRE to run the generator jar
RUN apk add --no-cache openjdk21-jre-headless

# Pre-seeds the `storageDir` from repsy-frontend/openapitools.json (~ is /root here). The CLI
# finds <version>.jar there and skips the download; the version is pinned only in that file.
COPY --from=openapi-jar / /root/.cache/openapi-generator-cli/

COPY repsy-frontend/package.json repsy-frontend/pnpm-lock.yaml repsy-frontend/pnpm-workspace.yaml ./
RUN pnpm install --frozen-lockfile --ignore-scripts

COPY repsy-backend/src/main/resources/openapi/openapi-spec.yaml /tmp/openapi-spec.yaml
COPY repsy-frontend/ .
RUN pnpm exec openapi-generator-cli generate \
    -i /tmp/openapi-spec.yaml \
    -g typescript-angular \
    -o src/generated/api \
    --additional-properties=fileNaming=kebab-case,ngVersion=21.0.0,withInterfaces=true,serviceSuffix=Api,serviceFileSuffix=.api

RUN pnpm run build:prod

# ─────────────────────────────────────────
# Stage 5: Build Spring Boot Backend
# ─────────────────────────────────────────
FROM eclipse-temurin:25-jdk-alpine AS backend-build

ARG MAVEN_OPTS_VALUE
ENV MAVEN_OPTS="${MAVEN_OPTS_VALUE}"
# RPS-2976: a checksum mismatch of a downloaded artifact fails the build instead of warning.
ENV MAVEN_ARGS="--strict-checksums -Daether.remoteRepositoryFilter.groupId=true -Daether.dependencyCollector.impl=bf -Daether.enhancedLocalRepository.split=true"

RUN apk add --no-cache maven

WORKDIR /app

COPY --from=protocols-build /root/.m2 /root/.m2

COPY pom.xml ./pom.xml
COPY repsy-backend/pom.xml ./repsy-backend/pom.xml

RUN --mount=type=cache,id=repsy-m2,target=/m2-cache,sharing=locked \
    mkdir -p /root/.m2/repository/cached && cp -an /m2-cache/. /root/.m2/repository/cached/ && \
    mvn -f ./repsy-backend/pom.xml dependency:go-offline -Dcheckstyle.skip=true -Dfmt.skip=true -B

COPY repsy-backend/src ./repsy-backend/src

# RPS-2347: the release and the full commit sha that GET /api/info reports. Declared here, after the sources, so a
# new value only rebuilds this layer. The jar is built in the image, so the values must come in as build arguments
# (release.yml passes them); without them the build reports the project version and "unknown".
ARG BUILD_SHA=unknown
ARG RELEASE_VERSION=

# RPS-2980: the last Maven step; its repository holds the downloads of every stage before it (each copies
# /root/.m2 from the previous one), so it alone writes them back to the cache mount.
RUN --mount=type=cache,id=repsy-m2,target=/m2-cache,sharing=locked \
    mkdir -p /root/.m2/repository/cached && cp -an /m2-cache/. /root/.m2/repository/cached/ && \
    mvn -f ./repsy-backend/pom.xml package -DskipTests -Dcheckstyle.skip=true -Dfmt.skip=true -B \
    -Dbuild.sha="${BUILD_SHA}" ${RELEASE_VERSION:+-Drelease.version="${RELEASE_VERSION}"} && \
    cp -a /root/.m2/repository/cached/. /m2-cache/

# ─────────────────────────────────────────
# Stage 6: Runtime
# ─────────────────────────────────────────
FROM eclipse-temurin:25-jre-alpine

WORKDIR /app

# RPS-2971: pg_dump and pg_restore of the database backup with PostgreSQL. A client takes servers of
# its own major version and older ones, so it follows the newest server major README supports.
RUN apk add --no-cache postgresql18-client

RUN addgroup -S appgroup && adduser -S appuser -G appgroup && \
    mkdir -p /app/data/password-reset /app/data/storage /app/certs && \
    chown -R appuser:appgroup /app/data /app/certs

COPY entrypoint.sh /app/entrypoint.sh
RUN chmod +x /app/entrypoint.sh

USER appuser

COPY --from=backend-build \
     /app/repsy-backend/target/repsy-backend.jar \
     app.jar

COPY --chown=appuser:appgroup --from=frontend-build /app/dist/panel-frontend/browser ./static/

# The image's own default database: embedded H2, so "docker run" with no other configuration works
# with no external dependencies (see README.md's Quick Start). Running from source (mvn
# spring-boot:run) keeps application.yml's own PostgreSQL default instead -- this ENV only affects
# the image. Any DB_URL passed at "docker run" time overrides this. See RPS-1173.
#
# RPS-1556: a crash (SIGKILL, OOM) right after a publish can lose the just-committed row(s) although
# the client was already told it succeeded -- H2's MVStore defers writing a committed transaction to
# this file by up to autoCommitDelay (default 500ms) AND only once enough unsaved memory has piled up,
# so a small, infrequent write can sit unflushed for longer still. Left at H2's default here on
# purpose (not WRITE_DELAY=0): that setting alone measurably still lost data under the app's real
# connection pool (2 of 5 crash/restart trials), because it disables the one periodic safety net
# (H2's own background writer) without replacing it with anything deterministic. The actual fix is
# H2CheckpointPostProcessor (repsy-backend), which runs `CHECKPOINT SYNC` -- a synchronous, whole-
# database flush+fsync -- after every protocol write, before the HTTP response is sent; that closes
# the race regardless of this URL's write-delay setting.
# RPS-1857: no DB_CLOSE_ON_EXIT=FALSE. With it H2 is never closed when the JVM exits, so every
# "docker stop" or restart leaves the database open: whatever H2 still held in memory (a user created in
# the panel, a login's refresh token) was lost, and after such a restart even the CHECKPOINT SYNC above
# stopped making a publish survive a crash (probed: 0 of 3 crash trials lost data without the option,
# every one lost data with it). H2 closes the database in its own shutdown hook instead.
ENV DB_URL="jdbc:h2:file:/app/data/repsy;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"

# Where an operator drops a marker file to reset a user's password (README "Forgot admin password?").
# It lives on the persisted volume whatever STORAGE_BASE_PATH is. See RPS-1107.
ENV PASSWORD_RESET_MARKER_DIR="/app/data/password-reset"

# Artifact files live on the volume too (RPS-1401). Without this, application.yml's default
# ${user.home}/.repsy is /home/appuser/.repsy, in the container's writable layer: the database would
# survive a container recreation and every artifact it points to would be gone. entrypoint.sh keeps
# using the old directory when it already holds data (an install that mounted it). DockerfileTest
# checks that every persisted path is under the VOLUME.
ENV STORAGE_BASE_PATH="/app/data/storage"

VOLUME /app/data

EXPOSE 8080 8443 9090 9443

ENTRYPOINT ["/app/entrypoint.sh"]
