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

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The SAML service provider key pair of the instance (RPS-2930), in PEM: the RSA key in PKCS#8 and
 * its X.509 certificate. Without both, SAML cannot be chosen. The next pair is published in the SP
 * metadata during a rotation.
 *
 * @param spKey {@code SSO_SAML_SP_KEY}
 * @param spCert {@code SSO_SAML_SP_CERT}
 * @param spKeyNext {@code SSO_SAML_SP_KEY_NEXT}
 * @param spCertNext {@code SSO_SAML_SP_CERT_NEXT}
 */
@ConfigurationProperties(prefix = "repsy.sso.saml")
public record SsoSamlProperties(
    @Nullable String spKey,
    @Nullable String spCert,
    @Nullable String spKeyNext,
    @Nullable String spCertNext) {}
