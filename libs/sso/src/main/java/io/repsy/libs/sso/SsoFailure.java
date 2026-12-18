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
package io.repsy.libs.sso;

/**
 * Why a protocol step was refused. Each product maps it to its own error code; the reason of the
 * {@link SsoProtocolException} is for its logs and audit trail, never for the person.
 */
public enum SsoFailure {
  /** The IdP could not be reached, answered an error or sent a document that cannot be used. */
  IDP_ERROR,
  /** The ID token or the SAML response failed a check. */
  TOKEN_INVALID,
  /** The answer belongs to no sign-in this product started (state, nonce or InResponseTo). */
  STATE_INVALID,
  /** The IdP sent no address, or says it did not verify it. */
  EMAIL_NOT_VERIFIED,
  /** The IdP metadata (SAML) is not usable. */
  IDP_METADATA_INVALID
}
