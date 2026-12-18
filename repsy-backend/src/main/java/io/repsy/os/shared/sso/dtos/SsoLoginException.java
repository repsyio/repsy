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
package io.repsy.os.shared.sso.dtos;

import io.repsy.libs.sso.SsoProtocolException;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;

/**
 * A refused SSO sign-in (RPS-2931): {@code code} is the error the panel is sent with, {@code
 * reason} the detail the audit log keeps.
 */
public class SsoLoginException extends RuntimeException {

  private final String code;
  private final String reason;

  public SsoLoginException(final String code, final String reason) {
    super(code + ": " + reason);
    this.code = code;
    this.reason = reason;
  }

  /** The refusal of a protocol step of {@code libs/sso}, with the shared error code. */
  public static SsoLoginException of(final SsoProtocolException refused) {
    final var code =
        switch (refused.failure()) {
          case IDP_ERROR -> ProtocolErrorCodes.SSO_IDP_ERROR;
          case TOKEN_INVALID -> ProtocolErrorCodes.SSO_TOKEN_INVALID;
          case STATE_INVALID -> ProtocolErrorCodes.SSO_STATE_INVALID;
          case EMAIL_NOT_VERIFIED -> ProtocolErrorCodes.SSO_EMAIL_NOT_VERIFIED;
          case IDP_METADATA_INVALID -> ProtocolErrorCodes.SSO_IDP_METADATA_INVALID;
        };
    return new SsoLoginException(code, refused.reason());
  }

  public String code() {
    return this.code;
  }

  public String reason() {
    return this.reason;
  }
}
