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

import io.repsy.libs.sso.saml.SamlConnectionInfo;
import io.repsy.libs.sso.saml.SamlResult;
import io.repsy.libs.sso.saml.SamlService;
import io.repsy.os.shared.sso.constants.SsoConstants;
import io.repsy.os.shared.sso.entities.SsoConnection;
import io.repsy.os.shared.sso.utils.SsoTokenUtils;
import java.net.URI;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * The SAML side of the instance's connection (RPS-2932). Repsy is the service provider: its entity
 * id is the URL of its metadata and its assertion consumer service takes HTTP-POST, both on the
 * address the instance is reached at ({@code baseUrl}, without a trailing slash).
 */
@Service
@RequiredArgsConstructor
public class SsoSamlService {

  private final SamlService samlService;

  /** Whether SAML is on: the instance has its SP key pair. */
  public boolean isConfigured() {
    return this.samlService.isConfigured();
  }

  /** The SP entity id: the URL of the SP metadata. */
  public static String entityId(final String baseUrl) {
    return baseUrl + SsoConstants.SAML_METADATA_PATH;
  }

  /** The assertion consumer service URL. */
  public static String acsUrl(final String baseUrl) {
    return baseUrl + SsoConstants.SAML_ACS_PATH;
  }

  /** The base URL an assertion consumer service URL was made from. */
  public static String baseUrlOf(final String acsUrl) {
    return acsUrl.endsWith(SsoConstants.SAML_ACS_PATH)
        ? acsUrl.substring(0, acsUrl.length() - SsoConstants.SAML_ACS_PATH.length())
        : acsUrl;
  }

  /** The SP metadata, for the IdP's administrator. */
  public String metadata(final SsoConnection connection, final String baseUrl) {
    return this.samlService.metadata(info(connection, baseUrl));
  }

  /** The IdP URL the browser goes to, with a signed {@code AuthnRequest}. */
  public URI authnRequest(
      final SsoConnection connection,
      final String baseUrl,
      final String requestId,
      final String relayState) {
    return this.samlService.authnRequest(info(connection, baseUrl), requestId, relayState);
  }

  /**
   * Checks the IdP's {@code SAMLResponse} against the connection and the request this sign-in
   * started, whose id is stored as {@code requestIdHash}.
   */
  public SamlResult read(
      final SsoConnection connection,
      final String baseUrl,
      final String encodedResponse,
      final String requestIdHash) {
    return this.samlService.read(
        info(connection, baseUrl),
        encodedResponse,
        requestId -> SsoTokenUtils.hash(requestId).equals(requestIdHash));
  }

  private static SamlConnectionInfo info(final SsoConnection connection, final String baseUrl) {
    return new SamlConnectionInfo(
        entityId(baseUrl),
        acsUrl(baseUrl),
        Objects.requireNonNullElse(connection.getIdpEntityId(), ""),
        Objects.requireNonNullElse(connection.getIdpSsoUrl(), ""),
        Objects.requireNonNullElse(connection.getIdpCertificates(), ""),
        connection.getGroupsAttribute());
  }
}
