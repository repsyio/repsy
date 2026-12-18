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

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.libs.sso.SsoProtocolException;
import io.repsy.libs.sso.saml.SamlIdpMetadata;
import io.repsy.libs.sso.saml.SamlMetadataService;
import io.repsy.os.generated.model.SsoConnectionForm;
import io.repsy.os.generated.model.SsoProtocol;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * The IdP metadata of a SAML connection (RPS-2932): pasted, or fetched from its URL through the
 * SSRF-safe client, on save and every day.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SsoSamlMetadataService {

  private final SamlMetadataService metadataService;

  /**
   * Fills the IdP fields of a SAML form from its metadata: the pasted XML, else the fetched URL.
   * Any other form, and a SAML form without either, is left as it is. Unusable metadata is 400
   * {@code ssoIdpMetadataInvalid}. Call it outside a transaction: it may wait for the IdP.
   */
  public void complete(final SsoConnectionForm form) {

    if (form.getProtocol() != SsoProtocol.SAML) {
      return;
    }

    final var xml = form.getIdpMetadataXml();
    final var url = form.getIdpMetadataUrl();
    final SamlIdpMetadata metadata;

    if (!isBlank(xml)) {
      metadata = this.parse(String.valueOf(xml));
    } else if (!isBlank(url)) {
      metadata = this.fetch(String.valueOf(url).strip());
    } else {
      return;
    }

    form.setIdpEntityId(metadata.entityId());
    form.setIdpSsoUrl(metadata.ssoUrl());
    form.setIdpCertificates(metadata.certificates());
    form.setIdpMetadataXml(null);
  }

  /** The metadata at {@code url}. */
  public SamlIdpMetadata fetch(final String url) {
    return invalidOnRefusal(() -> this.metadataService.fetch(url));
  }

  private SamlIdpMetadata parse(final String xml) {
    return invalidOnRefusal(() -> this.metadataService.parse(xml));
  }

  private static SamlIdpMetadata invalidOnRefusal(final Supplier<SamlIdpMetadata> step) {
    try {
      return step.get();
    } catch (final SsoProtocolException e) {
      log.debug("SAML metadata refused: {}", e.reason());
      throw new BadRequestException(ProtocolErrorCodes.SSO_IDP_METADATA_INVALID);
    }
  }

  private static boolean isBlank(final @Nullable String value) {
    return value == null || value.isBlank();
  }
}
