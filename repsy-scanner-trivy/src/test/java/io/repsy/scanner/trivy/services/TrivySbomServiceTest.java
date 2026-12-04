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

import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.libs.scanner.trivy.ScanJobStatusResponse;
import io.repsy.scanner.trivy.config.SbomProperties;
import io.repsy.scanner.trivy.config.TrivyScannerProperties;
import io.repsy.scanner.trivy.errors.TrivyScanException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TrivySbomServiceTest {

  private static final String BOM =
      "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.6\",\"components\":[{\"name\":\"a\"},{\"name\":\"b\"}]}";

  private final List<List<String>> commands = new ArrayList<>();

  private static TrivyScannerProperties properties() {
    return new TrivyScannerProperties(
        "trivy", 30, "db-repo", "java-db-repo", "/tmp/cache", Duration.ofHours(12));
  }

  private TrivySbomService service(final long maxBytes, final TrivyCommandRunner runner) {
    final TrivyCommandRunner recording =
        (command, timeoutSeconds) -> {
          this.commands.add(command);
          return runner.run(command, timeoutSeconds);
        };
    return new TrivySbomService(
        properties(), new SbomProperties(maxBytes), JsonMapper.builder().build(), recording);
  }

  private Path reportFile() {
    return Path.of(this.commands.getFirst().getLast());
  }

  @Test
  void convertsTheReportToACycloneDxDocumentAndDescribesIt() throws IOException {
    final var outcome = this.service(TrivyTestFiles.SBOM_MAX_BYTES, (c, t) -> BOM).generate("{}");

    final var bytes = BOM.getBytes(StandardCharsets.UTF_8);
    assertThat(outcome.error()).isNull();
    assertThat(outcome.info())
        .isEqualTo(
            new SbomInfo(
                SbomInfo.CYCLONEDX, "1.6", 2, bytes.length, TrivySbomService.sha256(bytes)));
    assertThat(outcome.path()).isNotNull();
    assertThat(Files.readString(outcome.path())).isEqualTo(BOM);
    Files.delete(outcome.path());
  }

  @Test
  void runsTrivyConvertOnTheReportAndDeletesTheReportAfterwards() {
    this.service(TrivyTestFiles.SBOM_MAX_BYTES, (c, t) -> BOM).generate("{\"Results\":[]}");

    assertThat(this.commands.getFirst())
        .containsSubsequence("trivy", "convert", "--format", "cyclonedx", "--quiet");
    assertThat(this.reportFile()).doesNotExist();
  }

  @Test
  void dropsADocumentLargerThanTheLimit() {
    final var outcome = this.service(10, (c, t) -> BOM).generate("{}");

    assertThat(outcome.error()).isEqualTo(ScanJobStatusResponse.SBOM_TOO_LARGE);
    assertThat(outcome.path()).isNull();
    assertThat(outcome.info()).isNull();
  }

  @Test
  void failsWhenTheOutputIsNotCycloneDx() {
    final var outcome = this.service(TrivyTestFiles.SBOM_MAX_BYTES, (c, t) -> "{}").generate("{}");

    assertThat(outcome.error()).isEqualTo(ScanJobStatusResponse.SBOM_FAILED);
  }

  @Test
  void failsWhenTheOutputIsNotJson() {
    final var outcome =
        this.service(TrivyTestFiles.SBOM_MAX_BYTES, (c, t) -> "not json").generate("{}");

    assertThat(outcome.error()).isEqualTo(ScanJobStatusResponse.SBOM_FAILED);
  }

  @Test
  void failsAndDeletesTheReportWhenTrivyFails() {
    final var outcome =
        this.service(
                TrivyTestFiles.SBOM_MAX_BYTES,
                (c, t) -> {
                  throw new TrivyScanException("trivy exited with code 1");
                })
            .generate("{}");

    assertThat(outcome.error()).isEqualTo(ScanJobStatusResponse.SBOM_FAILED);
    assertThat(this.reportFile()).doesNotExist();
  }
}
