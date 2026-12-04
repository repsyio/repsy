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

import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.libs.scanner.trivy.ScanJobStatusResponse;
import io.repsy.scanner.trivy.config.SbomProperties;
import io.repsy.scanner.trivy.config.TrivyScannerProperties;
import io.repsy.scanner.trivy.dtos.SbomOutcome;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Makes the CycloneDX SBOM of a scan from the JSON report the scan already produced: {@code trivy
 * convert} reads the report and needs no database and no second scan (RPS-2813). A failure never
 * fails the scan; the outcome then says why there is no SBOM.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TrivySbomService {

  private static final String CYCLONEDX_BOM_FORMAT = "CycloneDX";

  private final TrivyScannerProperties trivyProperties;
  private final SbomProperties sbomProperties;
  private final ObjectMapper objectMapper;
  private final TrivyCommandRunner runner;

  public SbomOutcome generate(final String reportJson) {
    Path report = null;

    try {
      report = Files.createTempFile("trivy-report-", ".json");
      Files.writeString(report, reportJson);

      final var document =
          this.runner
              .run(this.convertCommand(report), this.trivyProperties.timeoutSeconds())
              .getBytes(StandardCharsets.UTF_8);

      return this.store(document);
    } catch (final IOException | RuntimeException exception) {
      log.warn("Failed to make the SBOM of a scan", exception);
      return SbomOutcome.failed(ScanJobStatusResponse.SBOM_FAILED);
    } finally {
      deleteQuietly(report);
    }
  }

  private SbomOutcome store(final byte[] document) throws IOException {
    if (document.length > this.sbomProperties.maxBytes()) {
      log.warn(
          "Dropping an SBOM of {} bytes, more than the {} bytes allowed",
          document.length,
          this.sbomProperties.maxBytes());
      return SbomOutcome.failed(ScanJobStatusResponse.SBOM_TOO_LARGE);
    }

    final var info = this.describe(document);
    final var file = Files.createTempFile("sbom-", ".cdx.json");
    Files.write(file, document);

    return SbomOutcome.of(file, info);
  }

  private SbomInfo describe(final byte[] document) throws IOException {
    try {
      final var tree = this.objectMapper.readTree(document);

      if (!CYCLONEDX_BOM_FORMAT.equals(tree.path("bomFormat").asString())) {
        throw new IOException("trivy convert did not write a CycloneDX document");
      }

      return new SbomInfo(
          SbomInfo.CYCLONEDX,
          tree.path("specVersion").asString(),
          tree.path("components").size(),
          document.length,
          sha256(document));
    } catch (final JacksonException exception) {
      throw new IOException("trivy convert wrote no JSON", exception);
    }
  }

  private List<String> convertCommand(final Path report) {
    return List.of(
        this.trivyProperties.binaryPath(),
        "convert",
        "--format",
        "cyclonedx",
        "--quiet",
        report.toString());
  }

  static String sha256(final byte[] document) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(document));
    } catch (final NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is not available", exception);
    }
  }

  private static void deleteQuietly(final @Nullable Path path) {
    if (path == null) {
      return;
    }

    try {
      Files.deleteIfExists(path);
    } catch (final IOException exception) {
      log.warn("Failed to delete temporary file {}", path, exception);
    }
  }
}
