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
package io.repsy.libs.proxy.upstream;

import io.repsy.libs.proxy.http.GuardedHttpClientProvider;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient.Redirect;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.web.util.UriUtils;

/**
 * Reads files from the upstreams of a proxy repository (RPS-2977). The body is handed over as a
 * stream, so a file is never held in memory.
 */
@Slf4j
@RequiredArgsConstructor
public class UpstreamClient {

  private static final String USER_AGENT = "RepsyProxyClient";

  /** Until the headers of the answer are there; the body may take longer. */
  private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(30);

  private static final int OK = 200;
  private static final int CLIENT_ERROR_FIRST = 400;
  private static final int CLIENT_ERROR_LAST = 499;

  /** Request timeout and too many requests: the upstream did not say whether it has the file. */
  private static final Set<Integer> TEMPORARY = Set.of(408, 429);

  private final GuardedHttpClientProvider httpClients;

  /**
   * Asks the upstreams in order and answers the first one that has the file.
   *
   * @param upstreams The upstreams, first is asked first
   * @param path The path of the file below the URL of each upstream, not encoded
   * @return The body, to be closed by the caller; empty when no upstream has the file
   * @throws UpstreamUnavailableException when none had it and at least one could not be asked
   */
  public Optional<InputStream> fetch(final List<Upstream> upstreams, final String path)
      throws UpstreamUnavailableException {

    @Nullable IOException failure = null;

    for (final var upstream : upstreams) {
      try {
        final var body = this.fetch(upstream, path);

        if (body.isPresent()) {
          return body;
        }
      } catch (final IOException e) {
        log.warn("The upstream {} could not be asked for {}: {}", upstream.url(), path, reason(e));
        failure = e;
      }
    }

    if (failure != null) {
      throw new UpstreamUnavailableException("No upstream could answer", failure);
    }

    return Optional.empty();
  }

  private Optional<InputStream> fetch(final Upstream upstream, final String path)
      throws IOException {

    final var client =
        this.httpClients.get(
            upstream.sslValidationDisabled(), upstream.connectTimeout(), Redirect.ALWAYS);

    try {
      return bodyOf(client.send(request(upstream, path), BodyHandlers.ofInputStream()));
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted while waiting for the upstream", e);
    }
  }

  private static HttpRequest request(final Upstream upstream, final String path)
      throws IOException {

    try {
      final var builder =
          HttpRequest.newBuilder(uriOf(upstream.url(), path))
              .header("User-Agent", USER_AGENT)
              .timeout(RESPONSE_TIMEOUT)
              .GET();
      final var credentials = upstream.credentials();

      if (credentials != null) {
        builder.header("Authorization", basic(credentials));
      }

      return builder.build();
    } catch (final IllegalArgumentException e) {
      throw new IOException("The upstream URL is not usable", e);
    }
  }

  static URI uriOf(final String baseUrl, final String path) {

    final var base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    final var relative = path.startsWith("/") ? path.substring(1) : path;

    return URI.create(base + "/" + UriUtils.encodePath(relative, StandardCharsets.UTF_8));
  }

  private static String basic(final Upstream.Credentials credentials) {

    final var pair = credentials.username() + ":" + credentials.password();

    return "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8));
  }

  private static Optional<InputStream> bodyOf(final HttpResponse<InputStream> response)
      throws IOException {

    final var status = response.statusCode();

    if (status == OK) {
      return fileOf(response);
    }

    if (status < CLIENT_ERROR_FIRST || status > CLIENT_ERROR_LAST || TEMPORARY.contains(status)) {
      throw new IOException("The upstream answered " + status);
    }

    return Optional.empty();
  }

  /** A directory is answered with a redirect to its listing, which is not the file asked for. */
  private static Optional<InputStream> fileOf(final HttpResponse<InputStream> response)
      throws IOException {

    if (response.uri().getPath().endsWith("/")) {
      response.body().close();
      return Optional.empty();
    }

    return Optional.of(response.body());
  }

  /** The guarded client names the refused address only in the cause. */
  private static String reason(final IOException e) {

    final var cause = e.getCause();

    return cause == null ? String.valueOf(e.getMessage()) : e.getMessage() + " (" + cause + ")";
  }
}
