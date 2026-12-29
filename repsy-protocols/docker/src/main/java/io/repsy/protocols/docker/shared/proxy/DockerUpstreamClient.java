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
package io.repsy.protocols.docker.shared.proxy;

import io.repsy.libs.proxy.http.GuardedHttpClientProvider;
import io.repsy.libs.proxy.upstream.DigestCheckingInputStream;
import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.protocols.docker.shared.tag.dtos.ManifestDetails;
import io.repsy.protocols.oci.utils.OciMediaTypeUtils;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpClient.Redirect;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads manifests and blobs from the upstream registries of a Docker proxy repository (RPS-2991).
 * The first upstream that has the content answers. Content that does not match the digest it was
 * asked for is refused.
 */
@Slf4j
public class DockerUpstreamClient {

  private static final String USER_AGENT = "RepsyProxyClient";
  private static final String MANIFEST_TYPES =
      String.join(
          ", ",
          OciMediaTypeUtils.OCI_IMAGE_INDEX,
          OciMediaTypeUtils.OCI_MANIFEST_SCHEMA1,
          OciMediaTypeUtils.DOCKER_MANIFEST_LIST,
          OciMediaTypeUtils.DOCKER_MANIFEST_SCHEMA2);

  /** Until the headers of the answer are there; the body may take longer. */
  private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(30);

  /** The size a registry has to accept, by the distribution specification. */
  private static final int MAX_MANIFEST_BYTES = 4 * 1024 * 1024;

  private static final int OK = 200;
  private static final int UNAUTHORIZED = 401;
  private static final int CLIENT_ERROR_FIRST = 400;
  private static final int CLIENT_ERROR_LAST = 499;

  /** Request timeout and too many requests: the upstream did not say whether it has the image. */
  private static final Set<Integer> TEMPORARY = Set.of(408, 429);

  private final GuardedHttpClientProvider httpClients;
  private final ObjectMapper objectMapper;
  private final DockerUpstreamAuthenticator authenticator;

  public DockerUpstreamClient(
      final GuardedHttpClientProvider httpClients, final ObjectMapper objectMapper) {

    this.httpClients = httpClients;
    this.objectMapper = objectMapper;
    this.authenticator = new DockerUpstreamAuthenticator(objectMapper);
  }

  /**
   * The manifest or index of an image, as the upstream wrote it.
   *
   * @param upstreams The upstreams, first is asked first
   * @param reference A tag or a digest
   * @return empty when no upstream has it
   * @throws UpstreamUnavailableException when none had it and at least one could not be asked
   */
  public Optional<ManifestDetails> fetchManifest(
      final List<Upstream> upstreams, final String imageName, final String reference)
      throws UpstreamUnavailableException {

    return firstAnswer(
        upstreams,
        imageName,
        upstream -> {
          final var image = DockerUpstreamUrl.of(upstream.url(), imageName);
          final var response = this.get(upstream, image, image.manifest(reference));

          return response.isEmpty()
              ? Optional.empty()
              : Optional.of(
                  DockerProxyManifestUtils.read(
                      this.objectMapper, reference, textOf(response.get())));
        });
  }

  /**
   * A blob of an image. It is checked while it is read, so nothing is held in memory.
   *
   * @param upstreams The upstreams, first is asked first
   * @param digest A supported digest
   * @return The blob, to be closed by the caller; empty when no upstream has it
   * @throws UpstreamUnavailableException when none had it and at least one could not be asked
   */
  public Optional<UpstreamBlob> fetchBlob(
      final List<Upstream> upstreams, final String imageName, final String digest)
      throws UpstreamUnavailableException {

    return firstAnswer(
        upstreams,
        imageName,
        upstream -> {
          final var image = DockerUpstreamUrl.of(upstream.url(), imageName);

          return this.get(upstream, image, image.blob(digest))
              .map(response -> blobOf(response, digest));
        });
  }

  private static <T> Optional<T> firstAnswer(
      final List<Upstream> upstreams, final String imageName, final Attempt<T> attempt)
      throws UpstreamUnavailableException {

    @Nullable IOException failure = null;

    for (final var upstream : upstreams) {
      try {
        final var answer = attempt.ask(upstream);

        if (answer.isPresent()) {
          return answer;
        }
      } catch (final IOException e) {
        log.warn("The upstream {} failed for {}: {}", upstream.url(), imageName, reason(e));
        failure = e;
      }
    }

    if (failure != null) {
      throw new UpstreamUnavailableException("No upstream could answer", failure);
    }

    return Optional.empty();
  }

  private Optional<HttpResponse<InputStream>> get(
      final Upstream upstream, final DockerUpstreamUrl image, final URI uri) throws IOException {

    final var client =
        this.httpClients.get(
            upstream.sslValidationDisabled(), upstream.connectTimeout(), Redirect.NORMAL);

    try {
      final var known = this.authenticator.known(upstream, image);
      var response = send(client, uri, known.orElse(null));

      if (response.statusCode() == UNAUTHORIZED) {
        this.authenticator.forget(upstream, image);
        final var authorization = this.authenticator.answer(client, upstream, image, response);

        if (authorization.isEmpty()) {
          return Optional.empty();
        }

        response = send(client, uri, authorization.get());
      }

      if (response.statusCode() == OK) {
        return Optional.of(response);
      }

      requireRefusal(response.statusCode());

      return Optional.empty();
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted while waiting for the upstream", e);
    }
  }

  private static HttpResponse<InputStream> send(
      final HttpClient client, final URI uri, final @Nullable String authorization)
      throws IOException, InterruptedException {

    return client.send(request(uri, authorization), BodyHandlers.ofInputStream());
  }

  static HttpRequest request(final URI uri, final @Nullable String authorization)
      throws IOException {

    try {
      final var builder =
          HttpRequest.newBuilder(uri)
              .header("User-Agent", USER_AGENT)
              .timeout(RESPONSE_TIMEOUT)
              .GET();

      if (uri.getPath().contains("/manifests/")) {
        builder.header("Accept", MANIFEST_TYPES);
      }

      if (authorization != null) {
        builder.header("Authorization", authorization);
      }

      return builder.build();
    } catch (final IllegalArgumentException e) {
      throw new IOException("The upstream names a URL that is not usable", e);
    }
  }

  /** A client error says that the upstream does not have the image, any other that it failed. */
  static void requireRefusal(final int status) throws IOException {

    if (status < CLIENT_ERROR_FIRST || status > CLIENT_ERROR_LAST || TEMPORARY.contains(status)) {
      throw new IOException("The upstream answered " + status);
    }
  }

  private static String textOf(final HttpResponse<InputStream> response) throws IOException {

    try (var body = response.body()) {
      final var bytes = body.readNBytes(MAX_MANIFEST_BYTES + 1);

      if (bytes.length > MAX_MANIFEST_BYTES) {
        throw new IOException("The manifest of the upstream is too large");
      }

      return new String(bytes, StandardCharsets.UTF_8);
    }
  }

  private static UpstreamBlob blobOf(
      final HttpResponse<InputStream> response, final String digest) {

    final var length = response.headers().firstValueAsLong("Content-Length").orElse(-1);

    return new UpstreamBlob(new DigestCheckingInputStream(response.body(), digest, length), length);
  }

  /** The guarded client names the refused address only in the cause. */
  private static String reason(final IOException e) {

    final var cause = e.getCause();

    return cause == null ? String.valueOf(e.getMessage()) : e.getMessage() + " (" + cause + ")";
  }

  /** Asks one upstream; empty when it does not have the content. */
  @FunctionalInterface
  private interface Attempt<T> {

    Optional<T> ask(Upstream upstream) throws IOException;
  }
}
