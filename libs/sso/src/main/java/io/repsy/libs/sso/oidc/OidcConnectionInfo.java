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
package io.repsy.libs.sso.oidc;

import org.jspecify.annotations.Nullable;

/**
 * What the OIDC relying party needs of a connection.
 *
 * @param issuer the IdP's issuer, exactly as its discovery document names it
 * @param clientId the client id the IdP gave this product
 * @param clientSecret the client secret, in plain text
 * @param scopes the scopes asked for besides {@code openid email profile}, space separated
 * @param groupsClaim the claim that lists the person's groups, if any
 */
public record OidcConnectionInfo(
    String issuer,
    String clientId,
    String clientSecret,
    @Nullable String scopes,
    @Nullable String groupsClaim) {

  @Override
  public String toString() {
    return "OidcConnectionInfo[issuer=" + this.issuer + ", clientId=" + this.clientId + "]";
  }
}
