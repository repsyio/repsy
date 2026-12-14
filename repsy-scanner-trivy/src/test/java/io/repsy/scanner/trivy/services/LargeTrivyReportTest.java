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

import io.repsy.libs.scanner.trivy.ScanJobStatus;
import io.repsy.scanner.trivy.config.SbomProperties;
import io.repsy.scanner.trivy.config.TrivyScannerProperties;
import io.repsy.scanner.trivy.jobs.InMemoryJobStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/**
 * A scan whose report and SBOM are each larger than the whole heap (RPS-2889). The scan runs in a
 * JVM of its own with a small {@code -Xmx}, so that holding either of them as one String, byte
 * array or JSON tree runs out of memory there.
 */
class LargeTrivyReportTest {

  private static final int MAX_HEAP_MB = 96;
  private static final int FILLER_MB = 150;

  @TempDir Path tempDir;

  @Test
  void completesAScanWhoseReportAndSbomAreLargerThanTheHeap()
      throws IOException, InterruptedException {
    final var output = this.tempDir.resolve("child.log");
    final var child =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx" + MAX_HEAP_MB + "m",
                "-Djava.io.tmpdir=" + this.tempDir,
                "-cp",
                System.getProperty("java.class.path"),
                Scan.class.getName(),
                this.fakeTrivy().toString())
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
            .start();

    try {
      assertThat(child.waitFor(2, TimeUnit.MINUTES)).isTrue();
    } finally {
      child.destroyForcibly();
    }

    assertThat(Files.readString(output))
        .contains("RESULT COMPLETED findings=1 components=1 sbomError=null")
        .doesNotContain("OutOfMemoryError");
    assertThat(child.exitValue()).isZero();
  }

  // Writes a report and an SBOM of FILLER_MB each, in parts the scanner does not map.
  private Path fakeTrivy() throws IOException {
    final var file = this.tempDir.resolve("trivy");
    Files.writeString(
        file,
        """
        #!/bin/sh
        filler() {
          i=0
          while [ $i -lt %d ]; do
            printf '{"Name":"'
            head -c 1048576 /dev/zero | tr '\\0' x
            printf '"},'
            i=$((i + 1))
          done
        }
        case "$1" in
          version) echo '{"Version":"0.66.0"}' ;;
          convert)
            printf '{"bomFormat":"CycloneDX","specVersion":"1.6","metadata":{"tools":['
            filler
            printf '{}]},"components":[{"name":"a"}]}'
            ;;
          *)
            printf '{"Results":[{"Target":"t","Packages":['
            filler
            printf '{}],"Vulnerabilities":[{"VulnerabilityID":"CVE-1","PkgName":"a",'
            printf '"InstalledVersion":"1"}]}]}'
            ;;
        esac
        """
            .formatted(FILLER_MB));
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
    return file;
  }

  /** The child JVM: one docker scan with the real runner, its outcome on standard output. */
  static final class Scan {

    private Scan() {}

    public static void main(final String[] args) throws IOException {
      final var properties =
          new TrivyScannerProperties(args[0], 90, "db", "java-db", "cache", Duration.ofHours(12));
      final var mapper = JsonMapper.builder().build();
      final var runner = new ProcessTrivyCommandRunner();
      final var jobStore = new InMemoryJobStore();
      final var service =
          new TrivyScanService(
              properties,
              mapper,
              jobStore,
              runner,
              new TrivyDatabaseAccess(),
              // a limit above the size of the document, so that it is inspected and kept
              new TrivySbomService(
                  properties, new SbomProperties(1024L * 1024 * FILLER_MB * 2), mapper, runner),
              Runnable::run);

      service.submitDockerScan("scan-1", "img:1", null, false, "DOCKER", "img", "1");

      final var job = jobStore.get("scan-1").orElseThrow();

      if (job.status() != ScanJobStatus.COMPLETED) {
        System.out.println("RESULT " + job.status() + " " + job.errorMessage());
        return;
      }

      final var sbom = job.sbom();
      final var info = sbom.info();
      System.out.println(
          "RESULT "
              + job.status()
              + " findings="
              + job.result().findings().size()
              + " components="
              + (info == null ? null : info.componentCount())
              + " sbomError="
              + sbom.error());

      if (sbom.path() != null) {
        Files.delete(sbom.path());
      }
    }
  }
}
