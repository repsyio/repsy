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

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.libs.scanner.trivy.ScanJobStatusResponse;
import io.repsy.scanner.trivy.config.SbomProperties;
import io.repsy.scanner.trivy.config.TrivyScannerProperties;
import io.repsy.scanner.trivy.dtos.SbomOutcome;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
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

  // The document is a file from start to end, it is never held on the heap as a whole (RPS-2889).
  public SbomOutcome generate(final Path report) {
    Path document = null;

    try {
      document = Files.createTempFile("sbom-", ".cdx.json");
      this.runner.run(this.convertCommand(report), this.trivyProperties.timeoutSeconds(), document);

      final var outcome = this.inspect(document);

      if (outcome.path() != null) {
        // the outcome owns the file now; its job deletes it
        document = null;
      }

      return outcome;
    } catch (final IOException | RuntimeException exception) {
      log.warn("Failed to make the SBOM of a scan", exception);
      return SbomOutcome.failed(ScanJobStatusResponse.SBOM_FAILED);
    } finally {
      deleteQuietly(document);
    }
  }

  private SbomOutcome inspect(final Path document) throws IOException {
    final var size = Files.size(document);

    if (size > this.sbomProperties.maxBytes()) {
      log.warn(
          "Dropping an SBOM of {} bytes, more than the {} bytes allowed",
          size,
          this.sbomProperties.maxBytes());
      return SbomOutcome.failed(ScanJobStatusResponse.SBOM_TOO_LARGE);
    }

    return SbomOutcome.of(document, this.describe(document, size));
  }

  private SbomInfo describe(final Path document, final long size) throws IOException {
    try {
      final var bom = this.objectMapper.readValue(document, BomSummary.class);

      if (!CYCLONEDX_BOM_FORMAT.equals(bom.bomFormat())) {
        throw new IOException("trivy convert did not write a CycloneDX document");
      }

      return new SbomInfo(
          SbomInfo.CYCLONEDX,
          Objects.requireNonNullElse(bom.specVersion(), ""),
          bom.components() == null ? 0 : bom.components().size(),
          size,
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

  static String sha256(final Path document) throws IOException {
    try (var input = Files.newInputStream(document)) {
      final var digest = MessageDigest.getInstance("SHA-256");
      input.transferTo(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
      return HexFormat.of().formatHex(digest.digest());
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

  // What of a CycloneDX document the scan reports; the components are only counted.
  @JsonIgnoreProperties(ignoreUnknown = true)
  private record BomSummary(
      @Nullable String bomFormat,
      @Nullable String specVersion,
      @Nullable List<BomComponent> components) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  private record BomComponent() {}
}
