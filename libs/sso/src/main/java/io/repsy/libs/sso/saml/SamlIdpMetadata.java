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

/**
 * What a SAML connection takes from its identity provider's metadata.
 *
 * @param entityId the IdP's entity id
 * @param ssoUrl the HTTP-Redirect sign-in URL
 * @param certificates the signing certificates, PEM, one after the other
 */
public record SamlIdpMetadata(String entityId, String ssoUrl, String certificates) {}
