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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SamlCertificateUtilsTest {

  @Test
  @DisplayName("Certificates survive PEM and back, and text that is no PEM holds none")
  void roundTrip() {
    final var pem = SamlTestKeys.IDP_CERTIFICATE + SamlTestKeys.NEXT_CERTIFICATE;
    final var certificates = SamlCertificateUtils.parse(pem);

    assertThat(certificates).hasSize(2);
    assertThat(SamlCertificateUtils.parse(SamlCertificateUtils.toPem(certificates)))
        .isEqualTo(certificates);
    assertThat(SamlCertificateUtils.parse("not a certificate")).isEmpty();
  }
}
