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
package io.repsy.libs.proxy.upstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("The addresses an upstream names")
class UpstreamUrlUtilsTest {

  private static final Upstream.Credentials CREDENTIALS =
      new Upstream.Credentials("robot", "test-only");
  private static final Upstream ROOT = upstream("https://host.example");
  private static final Upstream TEAM = upstream("https://host.example/team/");
  private static final Upstream PLAIN = upstream("http://host.example:8080/team");

  private static Upstream upstream(final String url) {
    return new Upstream(url, true, Duration.ofSeconds(5), CREDENTIALS);
  }

  @ParameterizedTest
  @CsvSource({"https://host/a//,https://host/a", "https://host,https://host", "//,''"})
  @DisplayName("the slashes at the end are dropped")
  void trailingSlashes(final String url, final String expected) {
    assertThat(UpstreamUrlUtils.stripTrailingSlashes(url)).isEqualTo(expected);
  }

  @Test
  @DisplayName("an address that is none is a failure of the upstream")
  void parse() throws IOException {
    assertThat(UpstreamUrlUtils.parse("https://host/a")).isEqualTo(URI.create("https://host/a"));
    assertThatThrownBy(() -> UpstreamUrlUtils.parse("https://not a host/"))
        .isInstanceOf(IOException.class);
  }

  @Test
  @DisplayName("a file belongs to the upstream of its origin with the longest shared path")
  void owner() throws IOException {
    final var upstreams = List.of(ROOT, TEAM, PLAIN);

    assertThat(ownerOf(upstreams, "https://host.example/other/file")).isSameAs(ROOT);
    assertThat(ownerOf(upstreams, "https://HOST.example:443/team/file")).isSameAs(TEAM);
    assertThat(ownerOf(upstreams, "https://host.example/teammate/file")).isSameAs(ROOT);
    assertThat(ownerOf(upstreams, "http://host.example:8080/file")).isSameAs(PLAIN);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://cdn.example/team/file",
        "http://host.example/team/file",
        "https://host.example:8443/team/file",
        "mailto:file"
      })
  @DisplayName("a file of another origin gets neither credentials nor a disabled certificate check")
  void anotherOrigin(final String file) throws IOException {
    final var owner = ownerOf(List.of(ROOT, TEAM, PLAIN), file);

    assertThat(owner.url()).isEqualTo(file);
    assertThat(owner.credentials()).isNull();
    assertThat(owner.sslValidationDisabled()).isFalse();
    assertThat(owner.connectTimeout()).isEqualTo(Duration.ofSeconds(5));
  }

  private static Upstream ownerOf(final List<Upstream> upstreams, final String file)
      throws IOException {
    return UpstreamUrlUtils.ownerOf(upstreams, URI.create(file));
  }
}
