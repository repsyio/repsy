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
package io.repsy.libs.sso.http;

import java.io.Closeable;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;

/**
 * The {@link SsoHttpClient} of Apache HttpClient 5 that dials through the product's {@link
 * DnsResolver}: the resolver is where the product refuses non-public addresses (SSRF), because it
 * sees the address that is dialled. No redirects, retries, cookies or auth cache; {@code timeout}
 * on connect, socket and response.
 */
public final class ResolvingSsoHttpClient implements SsoHttpClient, Closeable {

  private static final int MAX_CONNECTIONS = 20;

  private final CloseableHttpClient client;

  public ResolvingSsoHttpClient(
      final DnsResolver resolver, final Duration timeout, final String userAgent) {
    final var limit = Timeout.of(timeout);
    final var connections =
        PoolingHttpClientConnectionManagerBuilder.create()
            .setDnsResolver(resolver)
            .setDefaultConnectionConfig(
                ConnectionConfig.custom().setConnectTimeout(limit).setSocketTimeout(limit).build())
            .setMaxConnTotal(MAX_CONNECTIONS)
            .build();

    this.client =
        HttpClients.custom()
            .setConnectionManager(connections)
            .setDefaultRequestConfig(RequestConfig.custom().setResponseTimeout(limit).build())
            .disableRedirectHandling()
            .disableAutomaticRetries()
            .disableCookieManagement()
            .disableAuthCaching()
            .setUserAgent(userAgent)
            .build();
  }

  @Override
  public String get(final URI uri, final String accept, final int maxBytes) throws IOException {
    final var get = new HttpGet(uri);
    get.setHeader(HttpHeaders.ACCEPT, accept);

    return this.client.execute(
        get,
        response -> {
          if (response.getCode() != HttpStatus.SC_OK) {
            throw new IOException("the IdP answered " + response.getCode());
          }
          return body(response, maxBytes);
        });
  }

  @Override
  public SsoHttpResponse post(
      final URI uri, final Map<String, List<String>> headers, final String body, final int maxBytes)
      throws IOException {
    final var post = new HttpPost(uri);

    for (final var header : headers.entrySet()) {
      for (final var value : header.getValue()) {
        post.addHeader(header.getKey(), value);
      }
    }

    post.setEntity(new StringEntity(body, StandardCharsets.UTF_8));

    return this.client.execute(
        post,
        response -> {
          final var contentType = response.getFirstHeader(HttpHeaders.CONTENT_TYPE);
          return new SsoHttpResponse(
              response.getCode(),
              contentType == null ? null : contentType.getValue(),
              body(response, maxBytes));
        });
  }

  @Override
  public void close() throws IOException {
    this.client.close();
  }

  private static String body(final ClassicHttpResponse response, final int maxBytes)
      throws IOException {
    final var entity = response.getEntity();

    if (entity == null) {
      return "";
    }

    final var bytes = entity.getContent().readNBytes(maxBytes + 1);

    if (bytes.length > maxBytes) {
      throw new IOException("the IdP answer is too large");
    }

    return new String(bytes, StandardCharsets.UTF_8);
  }
}
