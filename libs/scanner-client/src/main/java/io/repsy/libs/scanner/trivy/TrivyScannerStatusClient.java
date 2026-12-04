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
package io.repsy.libs.scanner.trivy;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "repsy.security.scanner", havingValue = "enabled")
public class TrivyScannerStatusClient {

  private static final String SCAN_PATH = "/scan/";
  private static final String SBOM_PATH = "/sbom";
  private static final String API_KEY_HEADER = "X-Scanner-Api-Key";

  private final TrivyScannerClientProperties properties;

  @Qualifier("trivyScannerRestClient")
  private final RestClient restClient;

  public ScanJobStatusResponse fetchStatus(final UUID scanId) {
    try {
      final var response =
          this.restClient
              .get()
              .uri(this.properties.scannerBaseUrl() + SCAN_PATH + scanId)
              .header(API_KEY_HEADER, this.properties.apiKey())
              .retrieve()
              .body(ScanJobStatusResponse.class);

      if (response == null) {
        throw new TrivyScanException("Scanner returned an empty status response");
      }

      return response;
    } catch (final RestClientResponseException exception) {
      if (exception.getStatusCode() == HttpStatus.NOT_FOUND) {
        throw new ScanJobNotFoundException(scanId);
      }

      throw new TrivyScanException(
          "Scanner status check failed: " + exception.getStatusCode(), exception);
    }
  }

  /**
   * Reads the SBOM of a completed scan with {@code reader}, streamed and never held as a whole.
   * Empty when the scanner has no SBOM for it (404: the job expired, failed or made none).
   */
  public <T> Optional<T> fetchSbom(final UUID scanId, final SbomReader<T> reader) {
    try {
      return this.restClient
          .get()
          .uri(this.properties.scannerBaseUrl() + SCAN_PATH + scanId + SBOM_PATH)
          .header(API_KEY_HEADER, this.properties.apiKey())
          .exchange(
              (request, response) -> {
                if (response.getStatusCode() == HttpStatus.NOT_FOUND) {
                  return Optional.<T>empty();
                }

                if (!response.getStatusCode().is2xxSuccessful()) {
                  throw new TrivyScanException(
                      "Scanner SBOM fetch failed: " + response.getStatusCode());
                }

                try (var body = response.getBody()) {
                  return Optional.of(reader.read(body));
                }
              });
    } catch (final ResourceAccessException exception) {
      // RestClient wraps an IOException of the connection or of the reader in this one.
      throw new TrivyScanException("Failed to fetch the SBOM", exception);
    }
  }

  /** Consumes the body of {@code GET /scan/{scanId}/sbom}. */
  @FunctionalInterface
  public interface SbomReader<T> {

    T read(InputStream body) throws IOException;
  }
}
