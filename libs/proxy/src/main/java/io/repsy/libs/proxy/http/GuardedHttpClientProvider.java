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

import java.net.http.HttpClient;
import java.net.http.HttpClient.Redirect;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import lombok.RequiredArgsConstructor;

/**
 * The HTTP clients of the proxy repositories (RPS-2986). A client is shared by every request with
 * the same settings, so connections are reused instead of being set up for each file.
 *
 * <p>The clients speak HTTP/1.1. Over HTTP/2 all downloads from one upstream would share a single
 * connection and its flow control window, and a few slow readers could stall the others.
 */
@RequiredArgsConstructor
public class GuardedHttpClientProvider {

  /** The timeout is set by users, so the number of clients is bounded. */
  static final int MAX_CLIENTS = 32;

  private static final float LOAD_FACTOR = 0.75f;

  private final OutboundUrlValidator outboundUrlValidator;

  // An evicted client is not closed: requests in flight finish, then it is garbage collected.
  private final Map<Settings, HttpClient> clients =
      Collections.synchronizedMap(
          new LinkedHashMap<>(MAX_CLIENTS, LOAD_FACTOR, true) {
            @Override
            protected boolean removeEldestEntry(final Map.Entry<Settings, HttpClient> eldest) {
              return this.size() > MAX_CLIENTS;
            }
          });

  /**
   * The shared client for these settings.
   *
   * @param sslValidationDisabled Whether every certificate chain is accepted
   * @param connectTimeout How long a connection may take
   * @param redirectPolicy {@code ALWAYS} also follows a redirect from https to http
   * @return The client
   */
  public HttpClient get(
      final boolean sslValidationDisabled,
      final Duration connectTimeout,
      final Redirect redirectPolicy) {

    return this.clients.computeIfAbsent(
        new Settings(sslValidationDisabled, connectTimeout, redirectPolicy), this::create);
  }

  private HttpClient create(final Settings settings) {

    final var builder =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(Redirect.NEVER)
            .connectTimeout(settings.connectTimeout());

    if (settings.sslValidationDisabled()) {
      try {
        builder.sslContext(createTrustAllSslContext());
      } catch (final GeneralSecurityException e) {
        throw new IllegalStateException("The SSL context could not be created", e);
      }
    }

    return new GuardedHttpClient(
        builder.build(), this.outboundUrlValidator, settings.redirectPolicy());
  }

  /**
   * Builds an SSL context that accepts every certificate chain. Only used for proxies that have SSL
   * validation explicitly disabled. The trust manager is deliberately a plain {@link
   * X509TrustManager} (not an extended one) so the JDK HttpClient keeps applying its HTTPS hostname
   * check, exactly as the former Apache SSLContextBuilder-based context did.
   */
  @SuppressWarnings("java:S4830") // the owner of the proxy turned the validation off
  static SSLContext createTrustAllSslContext() throws GeneralSecurityException {
    final var trustAll =
        new X509TrustManager() {
          @Override
          public void checkClientTrusted(final X509Certificate[] chain, final String authType) {
            // Accepts every chain on purpose: used only for a proxy with SSL validation disabled.
          }

          @Override
          public void checkServerTrusted(final X509Certificate[] chain, final String authType) {
            // Accepts every chain on purpose: used only for a proxy with SSL validation disabled.
          }

          @Override
          public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
          }
        };
    final var sslContext = SSLContext.getInstance("TLS");
    sslContext.init(null, new TrustManager[] {trustAll}, new SecureRandom());
    return sslContext;
  }

  private record Settings(
      boolean sslValidationDisabled, Duration connectTimeout, Redirect redirectPolicy) {}
}
