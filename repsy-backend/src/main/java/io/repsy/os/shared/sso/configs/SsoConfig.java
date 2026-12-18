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
package io.repsy.os.shared.sso.configs;

import io.repsy.libs.sso.constants.SsoProtocolConstants;
import io.repsy.libs.sso.http.ResolvingSsoHttpClient;
import io.repsy.libs.sso.http.SsoUrlUtils;
import io.repsy.libs.sso.oidc.OidcService;
import io.repsy.libs.sso.saml.OpenSamlUtils;
import io.repsy.libs.sso.saml.SamlKeyService;
import io.repsy.libs.sso.saml.SamlMetadataService;
import io.repsy.libs.sso.saml.SamlService;
import io.repsy.os.shared.sso.utils.SsoAddressUtils;
import java.util.Set;
import net.shibboleth.shared.xml.ParserPool;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The SSO beans of the instance (RPS-2930, RPS-2931, RPS-2932). The SAML key pair is read at
 * startup, so a key that is set but broken stops the instance instead of looking like "SAML off".
 * Every call to the IdP dials public addresses only, checked on the address that is dialled (SSRF),
 * follows no redirect and needs https, unless the host is in {@link
 * SsoHttpProperties#allowedHosts()}.
 */
@Configuration
public class SsoConfig {

  @Bean
  SamlKeyService samlKeyService(final SsoSamlProperties properties) {
    return new SamlKeyService(
        properties.spKey(), properties.spCert(), properties.spKeyNext(), properties.spCertNext());
  }

  @Bean(destroyMethod = "close")
  ResolvingSsoHttpClient ssoHttpClient(final SsoHttpProperties properties) {
    return new ResolvingSsoHttpClient(
        SsoAddressUtils.publicOnly(
            SystemDefaultDnsResolver.INSTANCE::resolve,
            SsoUrlUtils.normalize(properties.allowedHosts())),
        SsoProtocolConstants.IDP_TIMEOUT,
        "Repsy SSO");
  }

  @Bean
  OidcService oidcService(
      final ResolvingSsoHttpClient ssoHttpClient, final SsoHttpProperties properties) {
    return new OidcService(ssoHttpClient, Set.copyOf(properties.allowedHosts()));
  }

  /** OpenSAML, initialized once, and its parser without DOCTYPE (no XXE). */
  @Bean
  ParserPool samlParserPool() {
    return OpenSamlUtils.parserPool();
  }

  @Bean
  SamlService samlService(final SamlKeyService samlKeyService, final ParserPool samlParserPool) {
    return new SamlService(samlKeyService, samlParserPool);
  }

  @Bean
  SamlMetadataService samlMetadataService(
      final ParserPool samlParserPool,
      final ResolvingSsoHttpClient ssoHttpClient,
      final SsoHttpProperties properties) {
    return new SamlMetadataService(
        samlParserPool, ssoHttpClient, Set.copyOf(properties.allowedHosts()));
  }
}
