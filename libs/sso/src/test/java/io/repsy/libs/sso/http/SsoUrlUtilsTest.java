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
package io.repsy.libs.sso.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SsoUrlUtilsTest {

  private static final Set<String> HOSTS = SsoUrlUtils.normalize(List.of("IdP.Harness"));

  @Test
  @DisplayName("https is an IdP URL; http only to an allow-listed host")
  void idpUrls() {
    assertThat(SsoUrlUtils.isIdpUrl("HTTPS://idp.example/x", HOSTS)).isTrue();
    assertThat(SsoUrlUtils.isIdpUrl(" http://idp.harness:8080/x ", HOSTS)).isTrue();
    assertThat(SsoUrlUtils.isIdpUrl("http://idp.example/x", HOSTS)).isFalse();
    assertThat(SsoUrlUtils.isIdpUrl("ftp://idp.harness/x", HOSTS)).isFalse();
    assertThat(SsoUrlUtils.isIdpUrl("https:///nohost", HOSTS)).isFalse();
    assertThat(SsoUrlUtils.isIdpUrl("not a url ^", HOSTS)).isFalse();
    assertThat(SsoUrlUtils.isIdpUrl((URI) null, HOSTS)).isFalse();
    assertThat(SsoUrlUtils.isIdpUrl(URI.create("idp.example/relative"), HOSTS)).isFalse();
  }
}
