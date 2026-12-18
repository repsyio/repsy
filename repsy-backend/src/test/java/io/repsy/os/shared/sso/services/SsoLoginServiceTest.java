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

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SsoLoginService")
class SsoLoginServiceTest {

  @Test
  @DisplayName("only a path of the panel is kept as the return URL")
  void keepsOnlyAPanelPath() {
    assertThat(SsoLoginService.safeReturnUrl("/repos/x")).isEqualTo("/repos/x");
    assertThat(SsoLoginService.safeReturnUrl(null)).isNull();
    assertThat(SsoLoginService.safeReturnUrl("https://evil.example")).isNull();
    assertThat(SsoLoginService.safeReturnUrl("//evil.example")).isNull();
    assertThat(SsoLoginService.safeReturnUrl("/\\evil.example")).isNull();
    assertThat(SsoLoginService.safeReturnUrl("/" + "a".repeat(2048))).isNull();
  }
}
