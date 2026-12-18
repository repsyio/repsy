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
package io.repsy.libs.sso.saml;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.repsy.libs.sso.SsoFailure;
import io.repsy.libs.sso.SsoProtocolException;
import io.repsy.libs.sso.http.ResolvingSsoHttpClient;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The IdP metadata import, pasted and fetched. */
class SamlMetadataServiceTest {

  private static final TestSamlIdentityProvider IDP = new TestSamlIdentityProvider();
  private static final String ONE = IDP.metadata("https://idp.example", "https://idp.example/sso");

  private static HttpServer server;
  private static ResolvingSsoHttpClient http;
  private static SamlMetadataService service;

  @BeforeAll
  static void createService() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/metadata",
        exchange -> {
          final var bytes = ONE.getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, bytes.length);
          try (var out = exchange.getResponseBody()) {
            out.write(bytes);
          }
        });
    server.createContext(
        "/missing",
        exchange -> {
          exchange.sendResponseHeaders(404, -1);
          exchange.close();
        });
    server.start();
    http =
        new ResolvingSsoHttpClient(
            SystemDefaultDnsResolver.INSTANCE, Duration.ofSeconds(5), "Repsy SSO test");
    service = new SamlMetadataService(OpenSamlUtils.parserPool(), http, Set.of("127.0.0.1"));
  }

  @AfterAll
  static void stop() throws IOException {
    http.close();
    server.stop(0);
  }

  @Test
  @DisplayName("The entity id, the HTTP-Redirect sign-in URL and the certificate are read")
  void readsTheIdentityProvider() {
    final var metadata = service.parse(ONE);

    assertThat(metadata.entityId()).isEqualTo("https://idp.example");
    assertThat(metadata.ssoUrl()).isEqualTo("https://idp.example/sso");
    assertThat(metadata.certificates()).isEqualTo(IDP.certificatePem());
  }

  @Test
  @DisplayName("An EntitiesDescriptor with one identity provider is read")
  void readsAnEntitiesDescriptor() {
    final var wrapped =
        "<md:EntitiesDescriptor xmlns:md=\"urn:oasis:names:tc:SAML:2.0:metadata\">"
            + ONE
            + "</md:EntitiesDescriptor>";

    assertThat(service.parse(wrapped).entityId()).isEqualTo("https://idp.example");
  }

  @Test
  @DisplayName("Unusable metadata is refused: http, two providers, DOCTYPE, no key, not SAML")
  void refusesUnusableMetadata() {
    final var plainHttp = IDP.metadata("https://idp.example", "http://idp.example/sso");
    final var two = IDP.metadata("https://b.example", "https://b.example/sso");
    final var both =
        "<md:EntitiesDescriptor xmlns:md=\"urn:oasis:names:tc:SAML:2.0:metadata\">"
            + ONE
            + two
            + "</md:EntitiesDescriptor>";
    final var doctype = "<!DOCTYPE x [<!ENTITY e \"e\">]>" + ONE;
    final var noKey = ONE.replaceAll("(?s)<md:KeyDescriptor.*</md:KeyDescriptor>", "");
    final var encryptionKey = ONE.replace("use=\"signing\"", "use=\"encryption\"");
    final var noEntityId = ONE.replace("entityID=\"https://idp.example\"", "entityID=\"\"");

    for (final var xml :
        List.of(
            plainHttp,
            both,
            doctype,
            noKey,
            encryptionKey,
            noEntityId,
            "<x/>",
            "not xml",
            "x".repeat(1024 * 1024 + 1))) {
      expectInvalid(() -> service.parse(xml));
    }
  }

  @Test
  @DisplayName("Metadata is fetched from an allowed URL")
  void fetchesTheMetadata() {
    final var url = "http://127.0.0.1:" + server.getAddress().getPort() + "/metadata";

    assertThat(service.fetch(url).entityId()).isEqualTo("https://idp.example");
  }

  @Test
  @DisplayName("A URL that is not https, not a URL or that does not answer is refused")
  void refusesUnusableUrls() {
    final var missing = "http://127.0.0.1:" + server.getAddress().getPort() + "/missing";

    for (final var url :
        List.of("http://idp.example/metadata", "ftp://idp.example", "not a url ^", missing)) {
      expectInvalid(() -> service.fetch(url));
    }
  }

  private static void expectInvalid(final ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            SsoProtocolException.class,
            e -> assertThat(e.failure()).isEqualTo(SsoFailure.IDP_METADATA_INVALID));
  }
}
