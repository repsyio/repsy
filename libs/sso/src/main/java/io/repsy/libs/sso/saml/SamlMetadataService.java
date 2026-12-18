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

import io.repsy.libs.sso.SsoFailure;
import io.repsy.libs.sso.SsoProtocolException;
import io.repsy.libs.sso.constants.SsoProtocolConstants;
import io.repsy.libs.sso.http.SsoHttpClient;
import io.repsy.libs.sso.http.SsoUrlUtils;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import net.shibboleth.shared.xml.ParserPool;
import net.shibboleth.shared.xml.XMLParserException;
import org.jspecify.annotations.Nullable;
import org.opensaml.core.xml.XMLObject;
import org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport;
import org.opensaml.core.xml.io.UnmarshallingException;
import org.opensaml.saml.common.xml.SAMLConstants;
import org.opensaml.saml.saml2.metadata.Endpoint;
import org.opensaml.saml.saml2.metadata.EntitiesDescriptor;
import org.opensaml.saml.saml2.metadata.EntityDescriptor;
import org.opensaml.saml.saml2.metadata.IDPSSODescriptor;
import org.opensaml.security.credential.UsageType;
import org.opensaml.xmlsec.keyinfo.KeyInfoSupport;
import org.opensaml.xmlsec.signature.KeyInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The identity provider metadata of a SAML connection: its entity id, HTTP-Redirect sign-in URL and
 * signing certificates, from a pasted XML document or from a URL. A URL is fetched like every IdP
 * call (https, or http to an allow-listed host, through the product's {@link SsoHttpClient}, at
 * most {@link SsoProtocolConstants#MAX_SAML_DOCUMENT_BYTES}).
 *
 * <p>The metadata's own signature is not checked: the document comes from the administrator or over
 * https from the IdP they named. Every refusal is {@link SsoFailure#IDP_METADATA_INVALID}.
 */
public class SamlMetadataService {

  private static final Logger LOG = LoggerFactory.getLogger(SamlMetadataService.class);
  private static final String ACCEPT = "application/samlmetadata+xml, application/xml, */*";

  private final ParserPool parserPool;
  private final SsoHttpClient http;
  private final Set<String> httpHosts;

  /**
   * @param parserPool the secure parser of {@link OpenSamlUtils#parserPool()}
   * @param http the product's client to the IdPs
   * @param httpHosts the hosts that may be called over plain http (a test harness)
   */
  public SamlMetadataService(
      final ParserPool parserPool, final SsoHttpClient http, final Set<String> httpHosts) {
    this.parserPool = parserPool;
    this.http = http;
    this.httpHosts = SsoUrlUtils.normalize(httpHosts);
  }

  /** The metadata at {@code url}. */
  public SamlIdpMetadata fetch(final String url) {

    final var uri = this.checkedUri(url);

    try {
      return this.parse(this.http.get(uri, ACCEPT, SsoProtocolConstants.MAX_SAML_DOCUMENT_BYTES));
    } catch (final IOException e) {
      LOG.info("The SAML metadata at {} could not be fetched: {}", uri, e.getMessage());
      throw invalid("not fetched");
    }
  }

  /** The IdP's entity id, HTTP-Redirect sign-in URL and signing certificates of a metadata XML. */
  public SamlIdpMetadata parse(final String xml) {

    final var entity = identityProvider(this.unmarshal(xml));
    final var descriptor =
        Objects.requireNonNull(entity.getIDPSSODescriptor(SAMLConstants.SAML20P_NS));

    return new SamlIdpMetadata(
        Objects.requireNonNull(entity.getEntityID()),
        this.ssoUrlOf(descriptor),
        SamlCertificateUtils.toPem(signingCertificates(descriptor)));
  }

  private URI checkedUri(final String url) {

    final URI uri;

    try {
      uri = new URI(url.strip());
    } catch (final URISyntaxException _) {
      throw invalid("not a URL");
    }

    if (!SsoUrlUtils.isIdpUrl(uri, this.httpHosts)) {
      throw invalid("not https");
    }

    return uri;
  }

  private XMLObject unmarshal(final String xml) {

    if (xml.length() > SsoProtocolConstants.MAX_SAML_DOCUMENT_BYTES) {
      throw invalid("too large");
    }

    try {
      final var element =
          this.parserPool
              .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
              .getDocumentElement();
      final var unmarshaller =
          XMLObjectProviderRegistrySupport.getUnmarshallerFactory().getUnmarshaller(element);

      if (unmarshaller == null) {
        throw invalid("not SAML metadata");
      }

      return unmarshaller.unmarshall(element);
    } catch (final XMLParserException | UnmarshallingException _) {
      throw invalid("not parsable");
    }
  }

  private String ssoUrlOf(final IDPSSODescriptor descriptor) {
    return descriptor.getSingleSignOnServices().stream()
        .filter(service -> SAMLConstants.SAML2_REDIRECT_BINDING_URI.equals(service.getBinding()))
        .map(Endpoint::getLocation)
        .filter(location -> location != null && SsoUrlUtils.isIdpUrl(location, this.httpHosts))
        .findFirst()
        .orElseThrow(() -> invalid("no https HTTP-Redirect SingleSignOnService"));
  }

  private static List<X509Certificate> signingCertificates(final IDPSSODescriptor descriptor) {

    final var certificates = new ArrayList<X509Certificate>();

    for (final var key : descriptor.getKeyDescriptors()) {
      if (key.getUse() == null || key.getUse() == UsageType.SIGNING) {
        certificates.addAll(certificatesOf(key.getKeyInfo()));
      }
    }

    if (certificates.isEmpty()) {
      throw invalid("no signing certificate");
    }

    return certificates;
  }

  private static EntityDescriptor identityProvider(final XMLObject root) {

    final List<EntityDescriptor> entities =
        switch (root) {
          case EntityDescriptor entity -> List.of(entity);
          case EntitiesDescriptor all -> all.getEntityDescriptors();
          default -> List.of();
        };

    final var providers =
        entities.stream()
            .filter(entity -> entity.getIDPSSODescriptor(SAMLConstants.SAML20P_NS) != null)
            .toList();

    if (providers.size() != 1) {
      throw invalid("not one SAML 2.0 identity provider");
    }

    final var entity = providers.getFirst();

    if (entity.getEntityID() == null || entity.getEntityID().isBlank()) {
      throw invalid("no entityID");
    }

    return entity;
  }

  private static List<X509Certificate> certificatesOf(final @Nullable KeyInfo keyInfo) {

    if (keyInfo == null) {
      return List.of();
    }

    try {
      return KeyInfoSupport.getCertificates(keyInfo);
    } catch (final CertificateException _) {
      throw invalid("unreadable certificate");
    }
  }

  private static SsoProtocolException invalid(final String reason) {
    return new SsoProtocolException(SsoFailure.IDP_METADATA_INVALID, reason);
  }
}
