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

import org.jspecify.annotations.Nullable;

/**
 * What the SAML service provider needs of a connection.
 *
 * @param spEntityId this product's entity id for the connection
 * @param acsUrl this product's assertion consumer service URL for the connection
 * @param idpEntityId the IdP's entity id
 * @param idpSsoUrl the IdP's HTTP-Redirect sign-in URL
 * @param idpCertificates the IdP's signing certificates, PEM, one after the other
 * @param groupsAttribute the attribute that lists the person's groups, if any
 */
public record SamlConnectionInfo(
    String spEntityId,
    String acsUrl,
    String idpEntityId,
    String idpSsoUrl,
    String idpCertificates,
    @Nullable String groupsAttribute) {}
