/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.repsy.scanner.trivy.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.libs.scanner.trivy.ScanJobStatus;
import io.repsy.libs.scanner.trivy.ScanJobStatusResponse;
import io.repsy.scanner.trivy.config.TrivyScannerProperties;
import io.repsy.scanner.trivy.dtos.ScanJob;
import io.repsy.scanner.trivy.errors.SbomNotFoundException;
import io.repsy.scanner.trivy.errors.ScanJobNotFoundException;
import io.repsy.scanner.trivy.errors.ScanNotCompletedException;
import io.repsy.scanner.trivy.errors.TrivyScanException;
import io.repsy.scanner.trivy.jobs.InMemoryJobStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class TrivyScanServiceTest {

  @TempDir Path tempDir;

  private TrivyScannerProperties properties(final String binaryPath) {
    return new TrivyScannerProperties(
        binaryPath,
        30,
        "db-repo",
        "java-db-repo",
        this.tempDir.resolve("cache").toString(),
        Duration.ofHours(12));
  }

  @Test
  void endsTheImageCommandWithADoubleDashBeforeTheReference() throws IOException {
    final var argsFile = this.tempDir.resolve("args.txt");
    final var fakeTrivy = this.tempDir.resolve("trivy");
    Files.writeString(
        fakeTrivy,
        "#!/bin/sh\nfor arg in \"$@\"; do echo \"$arg\" >> '" + argsFile + "'; done\necho '{}'\n");
    Files.setPosixFilePermissions(fakeTrivy, PosixFilePermissions.fromString("rwxr-xr-x"));

    final var service =
        new TrivyScanService(
            this.properties(fakeTrivy.toString()),
            JsonMapper.builder().build(),
            new InMemoryJobStore(),
            new ProcessTrivyCommandRunner(),
            new TrivyDatabaseAccess(),
            TrivyTestFiles.sbomService(
                this.properties(fakeTrivy.toString()),
                JsonMapper.builder().build(),
                new ProcessTrivyCommandRunner()),
            Runnable::run);

    service.submitDockerScan("scan-1", "--config=/etc/passwd", null, false, "DOCKER", "img", "1");

    final List<String> args = Files.readAllLines(argsFile);
    assertThat(args).containsSequence("--", "--config=/etc/passwd");
    assertThat(args).containsSubsequence("image", "--format", "json");
  }

  // A fake trivy: `version` runs versionOutput (and counts its calls), everything else prints the
  // report JSON of a scan.
  private TrivyScanService serviceWithFakeTrivy(
      final String versionOutput, final String reportJson, final InMemoryJobStore jobStore)
      throws IOException {

    final var fakeTrivy = this.tempDir.resolve("trivy");
    Files.writeString(
        fakeTrivy,
        "#!/bin/sh\n"
            + "if [ \"$1\" = version ]; then\n"
            + "  echo x >> '"
            + this.tempDir.resolve("version-calls.txt")
            + "'\n"
            + versionOutput
            + "\nelse\n"
            + "  echo '"
            + reportJson
            + "'\nfi\n");
    Files.setPosixFilePermissions(fakeTrivy, PosixFilePermissions.fromString("rwxr-xr-x"));

    return new TrivyScanService(
        this.properties(fakeTrivy.toString()),
        JsonMapper.builder().build(),
        jobStore,
        new ProcessTrivyCommandRunner(),
        new TrivyDatabaseAccess(),
        TrivyTestFiles.sbomService(
            this.properties(fakeTrivy.toString()),
            JsonMapper.builder().build(),
            new ProcessTrivyCommandRunner()),
        Runnable::run);
  }

  private static String scannerVersionOf(final InMemoryJobStore jobStore, final String scanId) {
    final var job = jobStore.get(scanId).orElseThrow();
    assertThat(job.status()).isEqualTo(ScanJobStatus.COMPLETED);
    return job.result().scannerVersion();
  }

  @Test
  void reportsTheTrivyBinaryVersionWhenTheReportHasNone() throws IOException {
    final var jobStore = new InMemoryJobStore();
    final var service =
        this.serviceWithFakeTrivy("echo '{\"Version\":\"0.66.0\"}'", "{\"Results\":[]}", jobStore);

    service.submitDockerScan("scan-1", "img:1", null, false, "DOCKER", "img", "1");
    service.submitDockerScan("scan-2", "img:2", null, false, "DOCKER", "img", "2");

    assertThat(scannerVersionOf(jobStore, "scan-1")).isEqualTo("0.66.0");
    assertThat(scannerVersionOf(jobStore, "scan-2")).isEqualTo("0.66.0");
    // read once, not per scan
    assertThat(Files.readAllLines(this.tempDir.resolve("version-calls.txt"))).hasSize(1);
  }

  @Test
  void prefersAVersionThatTheReportCarries() throws IOException {
    final var jobStore = new InMemoryJobStore();
    final var service =
        this.serviceWithFakeTrivy(
            "echo '{\"Version\":\"0.66.0\"}'",
            "{\"Trivy\":{\"Version\":\"0.70.1\"},\"Results\":[]}",
            jobStore);

    service.submitDockerScan("scan-1", "img:1", null, false, "DOCKER", "img", "1");

    assertThat(scannerVersionOf(jobStore, "scan-1")).isEqualTo("0.70.1");
  }

  @Test
  void completesTheScanWithoutAVersionWhenTheVersionCommandFails() throws IOException {
    final var jobStore = new InMemoryJobStore();
    final var service = this.serviceWithFakeTrivy("exit 3", "{\"Results\":[]}", jobStore);

    service.submitDockerScan("scan-1", "img:1", null, false, "DOCKER", "img", "1");

    assertThat(scannerVersionOf(jobStore, "scan-1")).isNull();
  }

  // ghcr.io answers DENIED: invalid token, which Trivy does not treat as a reason to try the next
  // repository of a comma separated list, so the scanner walks the list itself (RPS-2333).
  @Test
  void downloadsTheDatabaseFromTheNextRepositoryWhenTheFirstOneFails() {
    final var commands = new ArrayList<List<String>>();
    final TrivyCommandRunner runner =
        TrivyTestFiles.runner(
            (command, timeoutSeconds) -> {
              if (command.contains("image")) {
                commands.add(command);
              }

              if (command.contains("ghcr.io/db:2")) {
                throw new TrivyScanException(
                    "trivy exited with code 1: failed to download vulnerability DB: DENIED: invalid token");
              }

              if (command.contains("version")) {
                throw new TrivyScanException("no version");
              }

              return "{\"Results\":[]}";
            });
    final var properties =
        new TrivyScannerProperties(
            "trivy",
            30,
            "ghcr.io/db:2, mirror.gcr.io/db:2",
            "ghcr.io/java-db:1,mirror.gcr.io/java-db:1",
            this.tempDir.resolve("cache").toString(),
            Duration.ofHours(12));
    final var jobStore = new InMemoryJobStore();
    final var service =
        new TrivyScanService(
            properties,
            JsonMapper.builder().build(),
            jobStore,
            runner,
            new TrivyDatabaseAccess(),
            TrivyTestFiles.sbomService(properties, JsonMapper.builder().build(), runner),
            Runnable::run);

    service.submitDockerScan("scan-1", "img:1", null, false, "DOCKER", "img", "1");

    assertThat(jobStore.get("scan-1").orElseThrow().status()).isEqualTo(ScanJobStatus.COMPLETED);
    assertThat(commands).hasSize(2);
    assertThat(commands.get(0))
        .containsSequence("--db-repository", "ghcr.io/db:2")
        .containsSequence("--java-db-repository", "ghcr.io/java-db:1");
    assertThat(commands.get(1))
        .containsSequence("--db-repository", "mirror.gcr.io/db:2")
        .containsSequence("--java-db-repository", "mirror.gcr.io/java-db:1");
  }

  private TrivyScanService serviceWith(
      final InMemoryJobStore jobStore, final String convertOutput) {
    final TrivyCommandRunner runner =
        TrivyTestFiles.runner(
            (command, timeoutSeconds) -> {
              if (command.contains("version")) {
                throw new TrivyScanException("no version");
              }

              return command.contains("convert") ? convertOutput : "{\"Results\":[]}";
            });
    final var properties = this.properties("trivy");

    return new TrivyScanService(
        properties,
        JsonMapper.builder().build(),
        jobStore,
        runner,
        new TrivyDatabaseAccess(),
        TrivyTestFiles.sbomService(properties, JsonMapper.builder().build(), runner),
        Runnable::run);
  }

  @Test
  void keepsTheSbomOfACompletedScan() {
    final var jobStore = new InMemoryJobStore();
    final var service =
        this.serviceWith(
            jobStore, "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.6\",\"components\":[]}");

    service.submitDockerScan("scan-1", "img:1", null, false, "DOCKER", "img", "1");

    final var sbom = service.getSbom("scan-1");
    assertThat(sbom.path()).exists();
    assertThat(sbom.info()).isNotNull();
    assertThat(sbom.info().specVersion()).isEqualTo("1.6");
  }

  @Test
  void completesTheScanWhenTheSbomFails() {
    final var jobStore = new InMemoryJobStore();
    final var service = this.serviceWith(jobStore, "not json");

    service.submitDockerScan("scan-1", "img:1", null, false, "DOCKER", "img", "1");

    final var job = jobStore.get("scan-1").orElseThrow();
    assertThat(job.status()).isEqualTo(ScanJobStatus.COMPLETED);
    assertThat(job.sbom()).isNotNull();
    assertThat(job.sbom().error()).isEqualTo(ScanJobStatusResponse.SBOM_FAILED);
    assertThatThrownBy(() -> service.getSbom("scan-1")).isInstanceOf(SbomNotFoundException.class);
  }

  @Test
  void answersNotFoundForTheSbomOfAnUnknownScan() {
    final var service = this.serviceWith(new InMemoryJobStore(), "{}");

    assertThatThrownBy(() -> service.getSbom("missing"))
        .isInstanceOf(ScanJobNotFoundException.class);
  }

  @Test
  void answersConflictForTheSbomOfAScanThatHasNotCompleted() {
    final var jobStore = new InMemoryJobStore();
    jobStore.putIfAbsent("scan-1", ScanJob.queued("scan-1"));
    final var service = this.serviceWith(jobStore, "{}");

    assertThatThrownBy(() -> service.getSbom("scan-1"))
        .isInstanceOf(ScanNotCompletedException.class);
  }
}
