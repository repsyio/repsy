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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("TrivyScannerStatusClient")
class TrivyScannerStatusClientTest {

  private static final String API_KEY = "test-key";

  private HttpServer server;

  @AfterEach
  void stopServer() {
    if (this.server != null) {
      this.server.stop(0);
    }
  }

  @Test
  @DisplayName("sends the api key and reads the status answer")
  void readsStatus() {
    final var apiKey = new AtomicReference<String>();
    final var scanId = UUID.randomUUID();

    this.startServer(
        exchange -> {
          apiKey.set(exchange.getRequestHeaders().getFirst("X-Scanner-Api-Key"));
          final var body = "{\"status\": \"RUNNING\"}".getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });

    final var response = this.client().fetchStatus(scanId);

    assertThat(response).isNotNull();
    assertThat(apiKey.get()).isEqualTo(API_KEY);
  }

  @Test
  @DisplayName("maps 404 to ScanJobNotFoundException")
  void notFoundIsScanJobNotFound() {
    this.startServer(
        exchange -> {
          exchange.sendResponseHeaders(404, -1);
          exchange.close();
        });

    final var client = this.client();
    final var scanId = UUID.randomUUID();

    assertThatThrownBy(() -> client.fetchStatus(scanId))
        .isInstanceOf(ScanJobNotFoundException.class);
  }

  @Test
  @DisplayName("maps another error status to TrivyScanException")
  void serverErrorIsScanException() {
    this.startServer(
        exchange -> {
          exchange.sendResponseHeaders(503, -1);
          exchange.close();
        });

    final var client = this.client();
    final var scanId = UUID.randomUUID();

    assertThatThrownBy(() -> client.fetchStatus(scanId))
        .isInstanceOf(TrivyScanException.class)
        .hasMessageContaining("Scanner status check failed")
        .hasMessageContaining("503");
  }

  @Test
  @DisplayName("reads the SBOM document with the given reader")
  void fetchesSbom() {
    final var path = new AtomicReference<String>();
    this.startServer(
        exchange -> {
          path.set(exchange.getRequestURI().getPath());
          final var body = "{\"bomFormat\":\"CycloneDX\"}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    final var scanId = UUID.randomUUID();

    final var document =
        this.client()
            .fetchSbom(scanId, body -> new String(body.readAllBytes(), StandardCharsets.UTF_8));

    assertThat(document).contains("{\"bomFormat\":\"CycloneDX\"}");
    assertThat(path.get()).isEqualTo("/scan/" + scanId + "/sbom");
  }

  @Test
  @DisplayName("answers no SBOM for a 404")
  void sbomNotFoundIsEmpty() {
    this.startServer(
        exchange -> {
          exchange.sendResponseHeaders(404, -1);
          exchange.close();
        });

    final var document = this.client().fetchSbom(UUID.randomUUID(), body -> "read");

    assertThat(document).isEmpty();
  }

  @Test
  @DisplayName("maps another SBOM error status to TrivyScanException")
  void sbomConflictIsScanException() {
    this.startServer(
        exchange -> {
          exchange.sendResponseHeaders(409, -1);
          exchange.close();
        });
    final var client = this.client();
    final var scanId = UUID.randomUUID();

    assertThatThrownBy(() -> client.fetchSbom(scanId, body -> "read"))
        .isInstanceOf(TrivyScanException.class)
        .hasMessageContaining("409");
  }

  @Test
  @DisplayName("maps a reader failure to TrivyScanException")
  void sbomReaderFailureIsScanException() {
    this.startServer(
        exchange -> {
          exchange.sendResponseHeaders(200, 2);
          exchange.getResponseBody().write("{}".getBytes(StandardCharsets.UTF_8));
          exchange.close();
        });
    final var client = this.client();
    final var scanId = UUID.randomUUID();
    final TrivyScannerStatusClient.SbomReader<String> reader =
        body -> {
          throw new IOException("disk full");
        };

    assertThatThrownBy(() -> client.fetchSbom(scanId, reader))
        .isInstanceOf(TrivyScanException.class);
  }

  private void startServer(final @NonNull HttpHandler handler) {
    try {
      this.server =
          HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    } catch (final IOException exception) {
      throw new IllegalStateException(exception);
    }

    this.server.createContext("/scan/", handler);
    this.server.start();
  }

  private @NonNull TrivyScannerStatusClient client() {
    final var properties =
        new TrivyScannerClientProperties(
            "http://127.0.0.1:" + this.server.getAddress().getPort(),
            API_KEY,
            5,
            3000,
            60,
            3,
            15,
            60,
            TrivyScannerClientProperties.DEFAULT_SUPPORTED_REPO_TYPES);

    return new TrivyScannerStatusClient(
        properties, new TrivyScannerRestClientConfig().trivyScannerRestClient(properties));
  }
}
