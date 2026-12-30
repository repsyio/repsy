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
package io.repsy.protocols.docker.shared.proxy;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("The referrers tag of an image")
class DockerProxyManifestUtilsTest {

  private static final String HEX = "0a".repeat(32);

  @Test
  @DisplayName("is its digest with a dash")
  void digestWithDash() {
    assertThat(DockerProxyManifestUtils.isReferrersTag("sha256-" + HEX)).isTrue();
    assertThat(DockerProxyManifestUtils.isReferrersTag("sha512-" + HEX + HEX)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"1.0", "sha256-0a", "sha256-latest"})
  @DisplayName("is no other tag")
  void otherTags(final String tag) {
    assertThat(DockerProxyManifestUtils.isReferrersTag(tag)).isFalse();
  }

  @Test
  @DisplayName("is neither a digest nor a signature")
  void digestAndSignature() {
    assertThat(DockerProxyManifestUtils.isReferrersTag("sha256:" + HEX)).isFalse();
    assertThat(DockerProxyManifestUtils.isReferrersTag("sha256-" + HEX + ".sig")).isFalse();
  }
}
