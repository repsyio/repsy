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
package io.repsy.os.shared.sso.utils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.os.generated.model.SsoConnectionForm;
import io.repsy.os.generated.model.SsoProtocol;
import io.repsy.os.shared.sso.SsoTestCertificates;
import jakarta.validation.ValidationException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("SsoConnectionValidationUtils")
class SsoConnectionValidationUtilsTest {

  private static SsoConnectionForm.SsoConnectionFormBuilder oidc() {
    return SsoConnectionForm.builder()
        .protocol(SsoProtocol.OIDC)
        .enabled(true)
        .issuer("https://idp.example.com")
        .clientId("repsy")
        .clientSecret("s3cret");
  }

  private static SsoConnectionForm.SsoConnectionFormBuilder saml() {
    return SsoConnectionForm.builder()
        .protocol(SsoProtocol.SAML)
        .enabled(true)
        .idpEntityId("https://idp.example.com/saml")
        .idpSsoUrl("https://idp.example.com/sso")
        .idpCertificates(SsoTestCertificates.IDP_CERTIFICATE);
  }

  private static void assertInvalid(final SsoConnectionForm form, final boolean secretStored) {
    assertThatThrownBy(() -> SsoConnectionValidationUtils.validate(form, secretStored, Set.of()))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  @DisplayName("an OIDC connection needs an https issuer, a client id and a secret")
  void oidcNeedsItsFields() {
    assertThatCode(() -> SsoConnectionValidationUtils.validate(oidc().build(), false, Set.of()))
        .doesNotThrowAnyException();
    assertThatCode(
            () ->
                SsoConnectionValidationUtils.validate(
                    oidc().clientSecret(null).build(), true, Set.of()))
        .doesNotThrowAnyException();
    assertInvalid(oidc().clientSecret(" ").build(), false);
    assertInvalid(oidc().issuer("http://idp.example.com").build(), false);
    assertInvalid(oidc().issuer(null).build(), false);
    assertInvalid(oidc().clientId("").build(), false);
  }

  @Test
  @DisplayName("a SAML connection needs an entity id, an https SSO URL and a certificate")
  void samlNeedsItsFields() {
    assertThatCode(() -> SsoConnectionValidationUtils.validate(saml().build(), false, Set.of()))
        .doesNotThrowAnyException();
    assertThatCode(
            () ->
                SsoConnectionValidationUtils.validate(
                    saml().idpMetadataUrl("https://idp.example.com/metadata").build(),
                    false,
                    Set.of()))
        .doesNotThrowAnyException();
    assertInvalid(saml().idpEntityId(null).build(), false);
    assertInvalid(saml().idpSsoUrl("ftp://idp.example.com").build(), false);
    assertInvalid(saml().idpCertificates("not a certificate").build(), false);
    assertInvalid(saml().idpMetadataUrl("http://idp.example.com/metadata").build(), false);
  }

  @Test
  @DisplayName("an IdP URL may be http when its host is allowed, and only then (RPS-2940)")
  void httpOfAnAllowedHost() {
    final var hosts = Set.of("keycloak.localhost");

    assertThatCode(
            () ->
                SsoConnectionValidationUtils.validate(
                    oidc().issuer("http://keycloak.localhost:8380/realms/x").build(), false, hosts))
        .doesNotThrowAnyException();
    assertThatCode(
            () ->
                SsoConnectionValidationUtils.validate(
                    saml()
                        .idpSsoUrl("http://keycloak.localhost:8380/sso")
                        .idpMetadataUrl("http://keycloak.localhost:8380/metadata")
                        .build(),
                    false,
                    hosts))
        .doesNotThrowAnyException();
    assertThatThrownBy(
            () ->
                SsoConnectionValidationUtils.validate(
                    oidc().issuer("http://idp.example.com").build(), false, hosts))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  @DisplayName("the allowed domains are trimmed, lower case and without duplicates")
  void normalizesDomains() {
    assertThat(SsoConnectionValidationUtils.allowedDomains(null)).isEmpty();
    assertThat(
            SsoConnectionValidationUtils.allowedDomains(
                List.of(" Example.COM", "example.com", "gmail.com", "a-b.example.org")))
        .containsExactly("example.com", "gmail.com", "a-b.example.org");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "example",
        "-example.com",
        "example-.com",
        "ex ample.com",
        "example..com",
        "@example.com",
        "example.com."
      })
  @DisplayName("a value that is not a domain name is refused")
  void refusesNonDomains(final String domain) {
    final var domains = List.of(domain);

    assertThatThrownBy(() -> SsoConnectionValidationUtils.allowedDomains(domains))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  @DisplayName("a null entry, a label over 63 and a name over 253 characters are refused")
  void refusesLongNames() {
    final var withNull = new ArrayList<String>();
    withNull.add(null);
    final var longName = String.join(".", IntStream.range(0, 64).mapToObj(i -> "abc").toList());

    assertThatThrownBy(() -> SsoConnectionValidationUtils.allowedDomains(withNull))
        .isInstanceOf(ValidationException.class);
    assertThat(SsoConnectionValidationUtils.isDomain("a".repeat(64) + ".com")).isFalse();
    assertThat(SsoConnectionValidationUtils.isDomain(longName)).isFalse();
    assertThat(SsoConnectionValidationUtils.isDomain("a".repeat(63) + ".com")).isTrue();
  }

  @Test
  @DisplayName("at most 50 domains")
  void refusesTooManyDomains() {
    final var fifty = IntStream.range(0, 50).mapToObj(i -> "d" + i + ".example.com").toList();
    final var fiftyOne = new ArrayList<>(fifty);
    fiftyOne.add("one-more.example.com");

    assertThat(SsoConnectionValidationUtils.allowedDomains(fifty)).hasSize(50);
    assertThatThrownBy(() -> SsoConnectionValidationUtils.allowedDomains(fiftyOne))
        .isInstanceOf(ValidationException.class);
    assertThat(SsoConnectionValidationUtils.allowedDomains(Arrays.asList("x.io", "X.io")))
        .containsExactly("x.io");
  }
}
