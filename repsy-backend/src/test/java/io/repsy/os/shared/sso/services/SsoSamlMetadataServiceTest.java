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
package io.repsy.os.shared.sso.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.libs.sso.SsoFailure;
import io.repsy.libs.sso.SsoProtocolException;
import io.repsy.libs.sso.saml.SamlIdpMetadata;
import io.repsy.libs.sso.saml.SamlMetadataService;
import io.repsy.os.generated.model.SsoConnectionForm;
import io.repsy.os.generated.model.SsoProtocol;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SsoSamlMetadataService")
class SsoSamlMetadataServiceTest {

  private static final SamlIdpMetadata METADATA =
      new SamlIdpMetadata("https://idp.example.com", "https://idp.example.com/sso", "PEM");

  private final SamlMetadataService metadataService = mock(SamlMetadataService.class);
  private final SsoSamlMetadataService service = new SsoSamlMetadataService(this.metadataService);

  @Test
  @DisplayName("an OIDC form and a SAML form without metadata are left as they are")
  void leavesOtherForms() {
    final var oidc = SsoConnectionForm.builder().protocol(SsoProtocol.OIDC).enabled(true).build();
    final var saml =
        SsoConnectionForm.builder()
            .protocol(SsoProtocol.SAML)
            .enabled(true)
            .idpEntityId("by-hand")
            .build();

    this.service.complete(oidc);
    this.service.complete(saml);

    assertThat(saml.getIdpEntityId()).isEqualTo("by-hand");
    verifyNoInteractions(this.metadataService);
  }

  @Test
  @DisplayName("the metadata URL fills the IdP fields and stays on the form")
  void fetchesTheUrl() {
    when(this.metadataService.fetch("https://idp.example.com/metadata")).thenReturn(METADATA);
    final var form =
        SsoConnectionForm.builder()
            .protocol(SsoProtocol.SAML)
            .enabled(true)
            .idpMetadataUrl(" https://idp.example.com/metadata ")
            .build();

    this.service.complete(form);

    assertThat(form.getIdpEntityId()).isEqualTo("https://idp.example.com");
    assertThat(form.getIdpSsoUrl()).isEqualTo("https://idp.example.com/sso");
    assertThat(form.getIdpCertificates()).isEqualTo("PEM");
    assertThat(form.getIdpMetadataUrl()).isEqualTo(" https://idp.example.com/metadata ");
  }

  @Test
  @DisplayName("pasted metadata wins over the URL, is not kept, and unusable metadata is 400")
  void parsesTheXml() {
    when(this.metadataService.parse("<good/>")).thenReturn(METADATA);
    when(this.metadataService.parse("<bad/>"))
        .thenThrow(new SsoProtocolException(SsoFailure.IDP_METADATA_INVALID, "no IdP"));
    final var good =
        SsoConnectionForm.builder()
            .protocol(SsoProtocol.SAML)
            .enabled(true)
            .idpMetadataXml("<good/>")
            .idpMetadataUrl("https://ignored.example")
            .build();
    final var bad =
        SsoConnectionForm.builder()
            .protocol(SsoProtocol.SAML)
            .enabled(true)
            .idpMetadataXml("<bad/>")
            .build();

    this.service.complete(good);

    assertThat(good.getIdpEntityId()).isEqualTo("https://idp.example.com");
    assertThat(good.getIdpMetadataXml()).isNull();
    assertThatThrownBy(() -> this.service.complete(bad))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("ssoIdpMetadataInvalid");
  }
}
