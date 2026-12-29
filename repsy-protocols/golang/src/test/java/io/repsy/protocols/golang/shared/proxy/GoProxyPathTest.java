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
package io.repsy.protocols.golang.shared.proxy;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("The paths a Go proxy repository asks an upstream for")
class GoProxyPathTest {

  @ParameterizedTest
  @CsvSource({
    "/example.com/mod/@latest,example.com/mod",
    "/example.com/mod/@v/list,example.com/mod",
    "/example.com/mod/@v/master.info,example.com/mod",
    "/example.com/mod/@v/v1.info,example.com/mod",
    "/example.com/mod/@v/v1.2.3+meta.info,example.com/mod",
    "/github.com/!burnt!sushi/toml/@v/!main.info,github.com/BurntSushi/toml",
  })
  @DisplayName("a list, the latest version and a query change upstream")
  void changing(final String path, final String modulePath) {
    assertThat(GoProxyPath.parse(path)).contains(new GoProxyPath(modulePath, path, true));
  }

  @ParameterizedTest
  @CsvSource({
    "/example.com/mod/@v/v1.2.3.info,example.com/mod",
    "/example.com/mod/@v/v1.2.3-!r!c1.mod,example.com/mod",
    "/example.com/mod/@v/v2.0.0+incompatible.zip,example.com/mod",
    "/golang.org/x/exp/@v/v0.0.0-20240101120000-0123456789ab.mod,golang.org/x/exp",
    "/golang.org/toolchain/@v/v0.0.1-go1.21.0.linux-amd64.zip,golang.org/toolchain",
    "/github.com/!burnt!sushi/toml/@v/v1.4.0.zip,github.com/BurntSushi/toml",
    "/gopkg.in/yaml.v3/@v/v3.0.1.zip,gopkg.in/yaml.v3",
  })
  @DisplayName("the files of a canonical version never change")
  void unchanging(final String path, final String modulePath) {
    assertThat(GoProxyPath.parse(path)).contains(new GoProxyPath(modulePath, path, false));
  }

  @Test
  @DisplayName("upper case letters a client did not escape are escaped")
  void escapes() {
    assertThat(GoProxyPath.parse("/github.com/BurntSushi/toml/@v/v1.0.0-RC1.mod"))
        .contains(
            new GoProxyPath(
                "github.com/BurntSushi/toml",
                "/github.com/!burnt!sushi/toml/@v/v1.0.0-!r!c1.mod",
                false));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/",
        "/@latest",
        "/@v/list",
        "/example.com/mod",
        "/sumdb/sum.golang.org/supported",
        "/sumdb/sum.golang.org/lookup/example.com/mod@v1.0.0",
        "/example.com/../mod/@v/list",
        "/.hidden/mod/@latest",
        "/example.com//mod/@v/list",
        "/example.com/mod?x/@v/list",
        "/example.com/mod/@v/",
        "/example.com/mod/@v/v1.0.0",
        "/example.com/mod/@v/v1.0.0.ziphash",
        "/example.com/mod/@v/.info",
        "/example.com/mod/@v/../v1.0.0.info",
        "/example.com/mod/@v/feature/x.info",
        "/example.com/mod/@v/master.mod",
        "/example.com/mod/@v/master.zip",
      })
  @DisplayName("any other path is not asked for")
  void otherPaths(final String path) {
    assertThat(GoProxyPath.parse(path)).isEmpty();
  }

  @Test
  @DisplayName("a zip names its .info")
  void infoOfZip() {
    final var zip = GoProxyPath.parse("/example.com/mod/@v/v1.0.0.zip").orElseThrow();

    assertThat(zip.isZip()).isTrue();
    assertThat(zip.infoOfZip())
        .isEqualTo(GoProxyPath.parse("/example.com/mod/@v/v1.0.0.info").orElseThrow());
    assertThat(zip.infoOfZip().isZip()).isFalse();
  }
}
