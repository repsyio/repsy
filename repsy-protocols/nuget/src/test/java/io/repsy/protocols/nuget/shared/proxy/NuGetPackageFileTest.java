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
package io.repsy.protocols.nuget.shared.proxy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("A file of a package that may be asked for upstream")
class NuGetPackageFileTest {

  @ParameterizedTest
  @CsvSource({
    "Demo.Pkg/1.0.0/demo.pkg.1.0.0.nupkg, demo.pkg, 1.0.0",
    "demo.pkg/1.0/Demo.Pkg.1.0.nupkg, demo.pkg, 1.0.0",
    "demo_pkg/1.2.3.0/demo_pkg.nuspec, demo_pkg, 1.2.3",
    "demo/1.2.3.4-Beta.1/demo.1.2.3.4-beta.1.nupkg, demo, 1.2.3.4-beta.1",
    "demo/1.0.0+abc/demo.1.0.0+abc.nupkg, demo, 1.0.0"
  })
  @DisplayName("is named by the lower case id and the normalized version")
  void parse(final String path, final String id, final String version) {
    assertThat(NuGetPackageFile.parse(path)).contains(new NuGetPackageFile(id, version));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "demo/1.0.0/demo.1.0.0.symbols.nupkg",
        "demo/1.0.0/other.1.0.0.nupkg",
        "demo/1.0.0/demo.2.0.0.nupkg",
        "demo/1.0.0/icon",
        "demo/index.json",
        "a/demo/1.0.0/demo.1.0.0.nupkg",
        "../1.0.0/...1.0.0.nupkg",
        "demo/latest/demo.latest.nupkg",
        "demo/1.0.0.0.0/demo.1.0.0.0.0.nupkg",
        "demo/1.0.0-/demo.1.0.0-.nupkg",
        "demo/1.0.0+/demo.1.0.0+.nupkg",
        "de mo/1.0.0/de mo.1.0.0.nupkg"
      })
  @DisplayName("has a valid id, a valid version and the name of the package or its manifest")
  void notAFile(final String path) {
    assertThat(NuGetPackageFile.parse(path)).isEmpty();
  }

  @Test
  @DisplayName("has the paths of the flat container")
  void paths() {
    final var file = new NuGetPackageFile("demo", "1.0.0");

    assertThat(file.nupkgPath()).isEqualTo("demo/1.0.0/demo.1.0.0.nupkg");
    assertThat(file.nuspecPath()).isEqualTo("demo/1.0.0/demo.nuspec");
  }

  @ParameterizedTest
  @ValueSource(strings = {"a", "_", "A.b-C_1", "a-1.2"})
  @DisplayName("an id is words with one dot or hyphen between them")
  void validId(final String id) {
    assertThat(NuGetUpstreamNames.normalizeId(id)).contains(id.toLowerCase(Locale.ROOT));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", ".", ".a", "-a", "a.", "a-", "a..b", "a.-b", "a b", "a/b", "a\n"})
  @DisplayName("an id with another character or a separator too many is not one")
  void invalidId(final String id) {
    assertThat(NuGetUpstreamNames.normalizeId(id)).isEmpty();
  }

  @Test
  @DisplayName("an id or a version that is too long is not one")
  void tooLong() {
    assertThat(NuGetUpstreamNames.normalizeId("a".repeat(100))).isPresent();
    assertThat(NuGetUpstreamNames.normalizeId("a".repeat(101))).isEmpty();
    assertThat(NuGetUpstreamNames.normalizeVersion("1.0.0-" + "a".repeat(200))).isEmpty();
  }
}
