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

import io.repsy.libs.proxy.upstream.LimitedInputStream;
import io.repsy.libs.proxy.upstream.Upstream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Obtains what an upstream registry asks for in the challenge of a 401: a token of its token
 * service, or the credentials themselves (RPS-2991). A token is kept until it is about to expire,
 * so the layers of an image do not each cost a refused request and a new token.
 */
@Slf4j
@RequiredArgsConstructor
final class DockerUpstreamAuthenticator {

  private static final int MAX_TOKENS = 10_000;

  /** Far above every real answer of a token service, which has a few kilobytes. */
  private static final long MAX_ANSWER_SIZE = 1024L * 1024;

  private static final float LOAD_FACTOR = 0.75f;
  private static final int INITIAL_CAPACITY = 16;

  /** What the token specification assumes when the answer names no lifetime. */
  private static final long DEFAULT_TOKEN_SECONDS = 60;

  private static final long MAX_TOKEN_SECONDS = 3600;
  private static final long EXPIRY_MARGIN_SECONDS = 10;
  private static final int OK = 200;

  /** An upstream writes the challenge, so neither part may backtrack. */
  private static final Pattern PARAMETER = Pattern.compile("\\b([a-zA-Z_]{1,32}+)=\"([^\"]*+)\"");

  private final ObjectMapper objectMapper;

  private final Map<TokenKey, Token> tokens =
      Collections.synchronizedMap(
          new LinkedHashMap<>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
            @Override
            protected boolean removeEldestEntry(final Map.Entry<TokenKey, Token> eldest) {
              return this.size() > MAX_TOKENS;
            }
          });

  /** The {@code Authorization} of an earlier answer for the same image, while it is valid. */
  Optional<String> known(final Upstream upstream, final DockerUpstreamUrl image) {

    return Optional.ofNullable(this.tokens.get(TokenKey.of(upstream, image)))
        .filter(token -> Instant.now().isBefore(token.usableUntil()))
        .map(Token::authorization);
  }

  void forget(final Upstream upstream, final DockerUpstreamUrl image) {
    this.tokens.remove(TokenKey.of(upstream, image));
  }

  /**
   * The {@code Authorization} the refused request asks for.
   *
   * @return empty when the upstream does not let this proxy in
   * @throws IOException when the token service could not be asked
   */
  Optional<String> answer(
      final HttpClient client,
      final Upstream upstream,
      final DockerUpstreamUrl image,
      final HttpResponse<?> refused)
      throws IOException, InterruptedException {

    final var challenge = refused.headers().firstValue("WWW-Authenticate").orElse("");
    final var scheme = challenge.split(" ", 2)[0].toLowerCase(Locale.ROOT);

    if (scheme.equals("basic")) {
      return Optional.ofNullable(upstream.credentials()).map(DockerUpstreamAuthenticator::basic);
    }

    if (!scheme.equals("bearer")) {
      return Optional.empty();
    }

    final var token = this.fetchToken(client, upstream, image, challenge);
    token.ifPresent(value -> this.tokens.put(TokenKey.of(upstream, image), value));

    return token.map(Token::authorization);
  }

  private Optional<Token> fetchToken(
      final HttpClient client,
      final Upstream upstream,
      final DockerUpstreamUrl image,
      final String challenge)
      throws IOException, InterruptedException {

    final var tokenUri = tokenUri(image, challenge);
    final var request = DockerUpstreamClient.request(tokenUri, authorization(upstream, tokenUri));
    final var response = client.send(request, BodyHandlers.ofInputStream());

    try (var body = new LimitedInputStream(response.body(), MAX_ANSWER_SIZE)) {
      if (response.statusCode() != OK) {
        DockerUpstreamClient.requireRefusal(response.statusCode());
        log.warn("The token service of {} answered {}", upstream.url(), response.statusCode());
        return Optional.empty();
      }

      return Optional.of(this.tokenOf(body));
    }
  }

  private static URI tokenUri(final DockerUpstreamUrl image, final String challenge)
      throws IOException {

    final var parameters = new LinkedHashMap<String, String>();
    final var matcher = PARAMETER.matcher(challenge);

    while (matcher.find()) {
      parameters.put(matcher.group(1).toLowerCase(Locale.ROOT), matcher.group(2));
    }

    final var realm = parameters.get("realm");

    if (realm == null) {
      throw new IOException("The upstream names no token service");
    }

    final var url = new StringBuilder(realm).append(realm.contains("?") ? '&' : '?');
    final var service = parameters.get("service");

    if (service != null) {
      url.append("service=").append(encode(service)).append('&');
    }

    url.append("scope=").append(encode(parameters.getOrDefault("scope", image.pullScope())));

    try {
      return URI.create(url.toString());
    } catch (final IllegalArgumentException e) {
      throw new IOException("The upstream names a token service that is not usable", e);
    }
  }

  /** Credentials for an https upstream never leave over plain http, whatever its answer names. */
  private static @Nullable String authorization(final Upstream upstream, final URI tokenUri)
      throws IOException {

    final var credentials = upstream.credentials();

    if (credentials == null) {
      return null;
    }

    if (upstream.url().toLowerCase(Locale.ROOT).startsWith("https:")
        && !"https".equalsIgnoreCase(tokenUri.getScheme())) {
      throw new IOException("The token service of an https upstream has to use https");
    }

    return basic(credentials);
  }

  private Token tokenOf(final InputStream body) throws IOException {

    final JsonNode answer;

    try {
      answer = this.objectMapper.readTree(body);
    } catch (final JacksonException e) {
      throw new IOException("The answer of the token service is not JSON", e);
    }

    final var token = answer.path("token").asString(answer.path("access_token").asString(""));

    if (token.isEmpty()) {
      throw new IOException("The token service answered no token");
    }

    final var seconds =
        Math.min(answer.path("expires_in").asLong(DEFAULT_TOKEN_SECONDS), MAX_TOKEN_SECONDS);

    return new Token("Bearer " + token, Instant.now().plusSeconds(seconds - EXPIRY_MARGIN_SECONDS));
  }

  private static String basic(final Upstream.Credentials credentials) {

    final var pair = credentials.username() + ":" + credentials.password();

    return "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8));
  }

  private static String encode(final String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  /** The credentials are part of the key, so new ones get a new token. */
  private record TokenKey(String origin, String name, Upstream.@Nullable Credentials credentials) {

    static TokenKey of(final Upstream upstream, final DockerUpstreamUrl image) {
      return new TokenKey(image.origin(), image.name(), upstream.credentials());
    }
  }

  private record Token(String authorization, Instant usableUntil) {}
}
