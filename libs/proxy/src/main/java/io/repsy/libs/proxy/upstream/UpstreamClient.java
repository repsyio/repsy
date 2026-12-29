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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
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

  private static final String ACCEPT_ENCODING = "Accept-Encoding";
  private static final String GZIP = "gzip";
  private static final int OK = 200;
  private static final int PARTIAL_CONTENT = 206;
  private static final int CLIENT_ERROR_FIRST = 400;
  private static final int CLIENT_ERROR_LAST = 499;

  /** Request timeout and too many requests: the upstream did not say whether it has the file. */
  private static final Set<Integer> TEMPORARY = Set.of(408, 429);

  /** RFC 9530 puts the value between colons; rubygems.org sends it in quotes. */
  private static final Pattern SHA256_DIGEST =
      Pattern.compile("(?i)sha-256=[:\"]?([A-Za-z0-9+/]{43}=)");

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

    return firstAnswer(
        upstreams,
        path,
        upstream ->
            this.fetch(upstream, () -> uriOf(upstream.url(), path), Map.of())
                .map(UpstreamFile::content));
  }

  /**
   * Asks the upstreams in order until one answers.
   *
   * @param upstreams The upstreams, first is asked first
   * @param subject What they are asked for, named in the log
   * @param call Asks one upstream: empty when it does not have it, an exception when it cannot say
   * @return The first answer; empty when no upstream has one
   * @throws UpstreamUnavailableException when none had it and at least one could not be asked
   */
  public static <T> Optional<T> firstAnswer(
      final List<Upstream> upstreams, final String subject, final UpstreamCall<T> call)
      throws UpstreamUnavailableException {

    @Nullable IOException failure = null;

    for (final var upstream : upstreams) {
      try {
        final var answer = call.ask(upstream);

        if (answer.isPresent()) {
          return answer;
        }
      } catch (final IOException e) {
        log.warn(
            "The upstream {} could not be asked for {}: {}", upstream.url(), subject, reason(e));
        failure = e;
      }
    }

    if (failure != null) {
      throw new UpstreamUnavailableException("No upstream could answer", failure);
    }

    return Optional.empty();
  }

  /**
   * Asks one upstream for an address of its own.
   *
   * @param uri The address; the credentials of the upstream are sent to it
   * @param headers The request headers; the answer is decompressed when they accept {@code gzip}
   * @return empty when the upstream does not have the file
   * @throws IOException when the upstream could not be asked or did not say
   */
  public Optional<UpstreamFile> fetch(
      final Upstream upstream, final URI uri, final Map<String, String> headers)
      throws IOException {

    return this.fetch(upstream, () -> uri, headers);
  }

  /**
   * Asks one upstream for the end of a file that only grows, to bring a copy of it up to date.
   *
   * @param offset The first byte that is asked for
   * @return empty when the upstream does not have the file, or not that much of it
   * @throws IOException when the upstream could not be asked or did not say
   */
  public Optional<UpstreamTail> fetchTail(final Upstream upstream, final URI uri, final long offset)
      throws IOException {

    final var response = this.send(upstream, () -> uri, Map.of("Range", "bytes=" + offset + "-"));
    final var partial = response.statusCode() == PARTIAL_CONTENT;

    return partial || isFound(response, uri)
        ? Optional.of(new UpstreamTail(fileOf(response, false), partial, sha256Of(response)))
        : Optional.empty();
  }

  /** {@code Repr-Digest} (RFC 9530) or its predecessor {@code Digest}. */
  private static @Nullable String sha256Of(final HttpResponse<InputStream> response) {

    final var headers = response.headers();

    return headers
        .firstValue("Repr-Digest")
        .or(() -> headers.firstValue("Digest"))
        .map(SHA256_DIGEST::matcher)
        .filter(Matcher::find)
        .map(matcher -> matcher.group(1))
        .orElse(null);
  }

  private Optional<UpstreamFile> fetch(
      final Upstream upstream, final Supplier<URI> uri, final Map<String, String> headers)
      throws IOException {

    final var response = this.send(upstream, uri, headers);

    return isFound(response, uri.get())
        ? Optional.of(fileOf(response, GZIP.equals(headers.get(ACCEPT_ENCODING))))
        : Optional.empty();
  }

  private HttpResponse<InputStream> send(
      final Upstream upstream, final Supplier<URI> uri, final Map<String, String> headers)
      throws IOException {

    final var client =
        this.httpClients.get(
            upstream.sslValidationDisabled(), upstream.connectTimeout(), Redirect.ALWAYS);

    try {
      return client.send(request(upstream, uri, headers), BodyHandlers.ofInputStream());
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted while waiting for the upstream", e);
    }
  }

  private static HttpRequest request(
      final Upstream upstream, final Supplier<URI> uri, final Map<String, String> headers)
      throws IOException {

    try {
      final var builder =
          HttpRequest.newBuilder(uri.get())
              .header("User-Agent", USER_AGENT)
              .timeout(RESPONSE_TIMEOUT)
              .GET();
      headers.forEach(builder::header);
      final var credentials = upstream.credentials();

      if (credentials != null) {
        builder.header("Authorization", basic(credentials));
      }

      return builder.build();
    } catch (final IllegalArgumentException e) {
      throw new IOException("The upstream URL is not usable", e);
    }
  }

  /**
   * The address of a path below the URL of an upstream.
   *
   * @param path The path, not encoded
   */
  public static URI uriOf(final String baseUrl, final String path) {

    final var base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    final var relative = path.startsWith("/") ? path.substring(1) : path;

    return URI.create(base + "/" + UriUtils.encodePath(relative, StandardCharsets.UTF_8));
  }

  private static String basic(final Upstream.Credentials credentials) {

    final var pair = credentials.username() + ":" + credentials.password();

    return "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8));
  }

  private static boolean isFound(final HttpResponse<InputStream> response, final URI asked)
      throws IOException {

    final var status = response.statusCode();

    if (status == OK) {
      return !isDirectory(response, asked);
    }

    if (status < CLIENT_ERROR_FIRST || status > CLIENT_ERROR_LAST || TEMPORARY.contains(status)) {
      throw new IOException("The upstream answered " + status);
    }

    return false;
  }

  /**
   * A directory is answered with a redirect to its listing, which is not the file asked for. An
   * address that ends with a slash asks for the listing itself.
   */
  private static boolean isDirectory(final HttpResponse<InputStream> response, final URI asked)
      throws IOException {

    if (endsWithSlash(asked) || !endsWithSlash(response.uri())) {
      return false;
    }

    response.body().close();

    return true;
  }

  private static boolean endsWithSlash(final URI uri) {
    return Objects.requireNonNullElse(uri.getPath(), "").endsWith("/");
  }

  /** An encoding that was not asked for belongs to the file, such as a {@code .tar.gz}. */
  private static UpstreamFile fileOf(
      final HttpResponse<InputStream> response, final boolean acceptsGzip) throws IOException {

    final var encoding = response.headers().firstValue("Content-Encoding").orElse("");

    if (acceptsGzip && GZIP.equalsIgnoreCase(encoding)) {
      return new UpstreamFile(new GZIPInputStream(response.body()), -1, response.uri());
    }

    return new UpstreamFile(
        response.body(),
        response.headers().firstValueAsLong("Content-Length").orElse(-1),
        response.uri());
  }

  /** The guarded client names the refused address only in the cause. */
  private static String reason(final IOException e) {

    final var cause = e.getCause();

    return cause == null ? String.valueOf(e.getMessage()) : e.getMessage() + " (" + cause + ")";
  }

  /** Asks one upstream. */
  @FunctionalInterface
  public interface UpstreamCall<T> {

    Optional<T> ask(Upstream upstream) throws IOException;
  }
}
