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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The SP key and its rotation pair. */
class SamlKeyServiceTest {

  @Test
  @DisplayName("Without a key SAML is off and nothing can be signed")
  void unsetKeyTurnsSamlOff() {
    final var keys = new SamlKeyService(null, " ", null, null);

    assertThat(keys.isConfigured()).isFalse();
    assertThat(keys.certificates()).isEmpty();
    assertThatThrownBy(keys::signingKey).isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("The current certificate is published first, the next one after it")
  void nextKeyIsPublishedAfterTheCurrentOne() {
    final var keys =
        new SamlKeyService(
            SamlTestKeys.IDP_KEY,
            SamlTestKeys.IDP_CERTIFICATE,
            SamlTestKeys.NEXT_KEY,
            SamlTestKeys.NEXT_CERTIFICATE);

    assertThat(keys.isConfigured()).isTrue();
    assertThat(keys.signingKey().getAlgorithm()).isEqualTo("RSA");
    assertThat(keys.certificates())
        .extracting(certificate -> certificate.getSubjectX500Principal().getName())
        .containsExactly("CN=idp.saml.example.test", "CN=next.saml.example.test");
  }

  @Test
  @DisplayName("A next key without its certificate is not published")
  void halfANextPairIsIgnored() {
    final var keys =
        new SamlKeyService(
            SamlTestKeys.IDP_KEY, SamlTestKeys.IDP_CERTIFICATE, SamlTestKeys.NEXT_KEY, null);

    assertThat(keys.certificates()).hasSize(1);
  }

  @Test
  @DisplayName("A key or certificate that is set but broken is refused")
  void brokenPemIsRefused() {
    assertThatThrownBy(
            () -> new SamlKeyService("not a key", SamlTestKeys.IDP_CERTIFICATE, null, null))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () -> new SamlKeyService(SamlTestKeys.IDP_KEY, "not a certificate", null, null))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () ->
                new SamlKeyService(
                    SamlTestKeys.IDP_KEY,
                    SamlTestKeys.IDP_CERTIFICATE,
                    "%%%",
                    SamlTestKeys.NEXT_CERTIFICATE))
        .isInstanceOf(IllegalStateException.class);
  }
}
