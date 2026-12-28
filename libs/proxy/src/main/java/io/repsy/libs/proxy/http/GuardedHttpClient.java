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
package io.repsy.libs.proxy.http;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import java.io.IOException;
import java.io.InputStream;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.BodySubscribers;
import java.net.http.HttpResponse.PushPromiseHandler;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import lombok.RequiredArgsConstructor;

/**
 * An {@link HttpClient} for the upstreams of a proxy repository (RPS-2986). It checks the address
 * of every request with {@link OutboundUrlValidator} and follows redirects itself, so each hop is
 * checked too: an upstream cannot redirect the server to a private address.
 *
 * <p>The {@code Authorization} header is sent on only to the same host. The body of an answer that
 * is not a 2xx is closed when it is a stream, because the callers only read a success and an unread
 * body would hold its connection for ever.
 *
 * <p>The check resolves the name before the connection does, so DNS rebinding is narrowed (both
 * share the DNS cache of the JVM) but not excluded.
 */
@RequiredArgsConstructor
final class GuardedHttpClient extends HttpClient {

  private static final int MAX_REDIRECTS = 5;
  private static final int HTTP_SUCCESS_CLASS = 2;
  private static final int STATUS_CLASS_DIVISOR = 100;
  private static final String LOCATION = "Location";
  private static final String AUTHORIZATION = "Authorization";
  private static final String HTTPS = "https";
  private static final Set<Integer> REDIRECT_STATUSES = Set.of(301, 302, 303, 307, 308);

  /** Never follows a redirect on its own. */
  private final HttpClient delegate;

  private final OutboundUrlValidator validator;
  private final Redirect redirectPolicy;

  @Override
  public <T> HttpResponse<T> send(final HttpRequest request, final BodyHandler<T> bodyHandler)
      throws IOException, InterruptedException {

    var current = request;

    for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
      this.requireAllowed(current.uri());

      final var response = this.delegate.send(current, discardingRedirects(bodyHandler));
      final var location = locationOf(response.statusCode(), response.headers());

      if (location.isEmpty()) {
        return closeUnlessSuccessful(response);
      }

      current = this.redirected(current, location.get());
    }

    throw new IOException("Too many redirects");
  }

  private void requireAllowed(final URI uri) throws IOException {

    if (uri.getHost() == null) {
      throw new IOException("The outbound URL has no host");
    }

    // Only the target matters: a signed URL of a content network may be longer than the limit the
    // validator sets for a URL a user enters.
    final var port = uri.getPort() == -1 ? "" : ":" + uri.getPort();

    try {
      this.validator.validate(uri.getScheme() + "://" + uri.getHost() + port);
    } catch (final BadRequestException e) {
      throw new IOException("The outbound URL is not allowed", e);
    }
  }

  private static <T> BodyHandler<T> discardingRedirects(final BodyHandler<T> bodyHandler) {

    return info ->
        locationOf(info.statusCode(), info.headers()).isPresent()
            ? BodySubscribers.replacing(null)
            : bodyHandler.apply(info);
  }

  private static Optional<String> locationOf(final int status, final HttpHeaders headers) {

    return REDIRECT_STATUSES.contains(status) ? headers.firstValue(LOCATION) : Optional.empty();
  }

  private HttpRequest redirected(final HttpRequest request, final String location)
      throws IOException {

    try {
      final var target = request.uri().resolve(location);
      final var downgrade = isDowngrade(request.uri(), target);

      if (downgrade && this.redirectPolicy != Redirect.ALWAYS) {
        throw new IOException("A redirect from https to http is not followed");
      }

      final var keepAuthorization = !downgrade && isSameHost(request.uri(), target);

      return HttpRequest.newBuilder(
              request, (name, _) -> keepAuthorization || !AUTHORIZATION.equalsIgnoreCase(name))
          .uri(target)
          .build();
    } catch (final IllegalArgumentException e) {
      throw new IOException("The redirect location is not a usable URL", e);
    }
  }

  private static boolean isDowngrade(final URI from, final URI to) {

    return HTTPS.equalsIgnoreCase(from.getScheme()) && !HTTPS.equalsIgnoreCase(to.getScheme());
  }

  /** The same host on the same port, or its move from the http to the https default port. */
  private static boolean isSameHost(final URI from, final URI to) {

    if (from.getHost() == null || !from.getHost().equalsIgnoreCase(to.getHost())) {
      return false;
    }

    final var upgrade = from.getPort() == -1 && to.getPort() == -1;

    return upgrade || from.getPort() == to.getPort();
  }

  private static <T> HttpResponse<T> closeUnlessSuccessful(final HttpResponse<T> response)
      throws IOException {

    if (response.statusCode() / STATUS_CLASS_DIVISOR != HTTP_SUCCESS_CLASS
        && response.body() instanceof final InputStream body) {
      body.close();
    }

    return response;
  }

  /** Not used by the proxies; refused so that no call goes out unchecked. */
  @Override
  public <T> CompletableFuture<HttpResponse<T>> sendAsync(
      final HttpRequest request, final BodyHandler<T> bodyHandler) {

    throw new UnsupportedOperationException("Only send is supported");
  }

  /** Not used by the proxies; refused so that no call goes out unchecked. */
  @Override
  public <T> CompletableFuture<HttpResponse<T>> sendAsync(
      final HttpRequest request,
      final BodyHandler<T> bodyHandler,
      final PushPromiseHandler<T> pushPromiseHandler) {

    throw new UnsupportedOperationException("Only send is supported");
  }

  @Override
  public Optional<CookieHandler> cookieHandler() {
    return this.delegate.cookieHandler();
  }

  @Override
  public Optional<Duration> connectTimeout() {
    return this.delegate.connectTimeout();
  }

  @Override
  public Redirect followRedirects() {
    return this.redirectPolicy;
  }

  @Override
  public Optional<ProxySelector> proxy() {
    return this.delegate.proxy();
  }

  @Override
  public SSLContext sslContext() {
    return this.delegate.sslContext();
  }

  @Override
  public SSLParameters sslParameters() {
    return this.delegate.sslParameters();
  }

  @Override
  public Optional<Authenticator> authenticator() {
    return this.delegate.authenticator();
  }

  @Override
  public Version version() {
    return this.delegate.version();
  }

  @Override
  public Optional<Executor> executor() {
    return this.delegate.executor();
  }
}
