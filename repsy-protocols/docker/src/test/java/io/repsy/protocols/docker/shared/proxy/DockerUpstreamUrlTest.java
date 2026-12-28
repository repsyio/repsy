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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** RPS-2991: the path of an upstream URL is the namespace of its images. */
@DisplayName("The address of an image in an upstream registry")
class DockerUpstreamUrlTest {

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "https://registry-1.docker.io, https://registry-1.docker.io/v2/library/app/manifests/1",
    "https://docker.io/, https://registry-1.docker.io/v2/library/app/manifests/1",
    "https://Docker.io/bitnami/, https://registry-1.docker.io/v2/bitnami/app/manifests/1",
    "https://ghcr.io/astral-sh, https://ghcr.io/v2/astral-sh/app/manifests/1",
    "https://quay.io/a/b, https://quay.io/v2/a/b/app/manifests/1",
    "http://registry.local:5000, http://registry.local:5000/v2/app/manifests/1"
  })
  @DisplayName("is built from the URL of the upstream and the name of the image")
  void addressesAnImage(final String upstream, final String manifest) throws Exception {
    assertThat(DockerUpstreamUrl.of(upstream, "app").manifest("1")).hasToString(manifest);
  }

  @Test
  @DisplayName("names the scope to pull it")
  void namesTheScope() throws Exception {
    assertThat(DockerUpstreamUrl.of("https://ghcr.io/astral-sh", "uv").pullScope())
        .isEqualTo("repository:astral-sh/uv:pull");
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"https://a b", "https:///path"})
  @DisplayName("is refused for a URL without a usable host")
  void refusesAnUnusableUrl(final String upstream) {
    assertThatThrownBy(() -> DockerUpstreamUrl.of(upstream, "app")).isInstanceOf(IOException.class);
  }
}
