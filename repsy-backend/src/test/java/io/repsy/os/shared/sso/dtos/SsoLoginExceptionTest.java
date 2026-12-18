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

import static org.assertj.core.api.Assertions.assertThat;

import io.repsy.libs.sso.SsoFailure;
import io.repsy.libs.sso.SsoProtocolException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("SsoLoginException")
class SsoLoginExceptionTest {

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({
    "IDP_ERROR, ssoIdpError",
    "TOKEN_INVALID, ssoTokenInvalid",
    "STATE_INVALID, ssoStateInvalid",
    "EMAIL_NOT_VERIFIED, ssoEmailNotVerified",
    "IDP_METADATA_INVALID, ssoIdpMetadataInvalid"
  })
  @DisplayName("a refusal of libs/sso keeps its reason and gets the shared error code")
  void mapsTheFailure(final SsoFailure failure, final String code) {
    final var refused = SsoLoginException.of(new SsoProtocolException(failure, "why"));

    assertThat(refused.code()).isEqualTo(code);
    assertThat(refused.reason()).isEqualTo("why");
    assertThat(refused).hasMessage(code + ": why");
  }
}
