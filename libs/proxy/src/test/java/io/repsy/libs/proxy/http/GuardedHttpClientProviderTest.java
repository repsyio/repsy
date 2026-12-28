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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.net.http.HttpClient;
import java.net.http.HttpClient.Redirect;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** RPS-2986: the clients of the proxies are shared, bounded in number and keep the settings. */
class GuardedHttpClientProviderTest {

  private static final Duration TIMEOUT = Duration.ofSeconds(5);

  private final GuardedHttpClientProvider provider =
      new GuardedHttpClientProvider(mock(OutboundUrlValidator.class));

  /**
   * RPS-1808: the trust-all SSL context used for proxies with SSL validation disabled is built with
   * the JDK only. Pins that it is a usable, initialised TLS context.
   */
  @Test
  void trustAllContextIsAnInitialisedTlsContext() throws Exception {
    final var context = GuardedHttpClientProvider.createTrustAllSslContext();

    assertThat(context.getProtocol()).isEqualTo("TLS");
    // createSSLEngine throws if the context was not initialised
    assertThat(context.createSSLEngine().getSupportedProtocols()).contains("TLSv1.3");
  }

  @Test
  void sameSettingsShareOneClient() {
    final var client = this.provider.get(false, TIMEOUT, Redirect.ALWAYS);

    assertThat(this.provider.get(false, TIMEOUT, Redirect.ALWAYS)).isSameAs(client);
    assertThat(this.provider.get(true, TIMEOUT, Redirect.ALWAYS)).isNotSameAs(client);
    assertThat(this.provider.get(false, TIMEOUT, Redirect.NORMAL)).isNotSameAs(client);
  }

  @Test
  void theOldestClientIsDroppedWhenThereAreTooMany() {
    final var first = this.provider.get(false, TIMEOUT, Redirect.ALWAYS);

    for (int i = 1; i <= GuardedHttpClientProvider.MAX_CLIENTS; i++) {
      this.provider.get(false, TIMEOUT.plusMillis(i), Redirect.ALWAYS);
    }

    assertThat(this.provider.get(false, TIMEOUT, Redirect.ALWAYS)).isNotSameAs(first);
  }

  @Test
  void clientKeepsItsSettings() {
    final var client = this.provider.get(true, TIMEOUT, Redirect.NORMAL);

    assertThat(client.connectTimeout()).contains(TIMEOUT);
    assertThat(client.followRedirects()).isEqualTo(Redirect.NORMAL);
    assertThat(client.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
    assertThat(client.sslContext().getProtocol()).isEqualTo("TLS");
    assertThat(client.sslParameters()).isNotNull();
    assertThat(client.cookieHandler()).isEmpty();
    assertThat(client.proxy()).isEmpty();
    assertThat(client.authenticator()).isEmpty();
    assertThat(client.executor()).isEmpty();
  }
}
