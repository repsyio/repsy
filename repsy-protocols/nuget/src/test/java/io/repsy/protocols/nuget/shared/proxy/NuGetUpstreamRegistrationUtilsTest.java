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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayName("The registration of an upstream as this repository answers it")
class NuGetUpstreamRegistrationUtilsTest {

  private static final String BASE = "https://repsy.test/nuget";
  private static final String REGISTRATION = BASE + "/v3/registration/demo";
  private static final String NUPKG = BASE + "/v3/package/demo/1.0.0/demo.1.0.0.nupkg";
  private static final String INDEX =
      """
      {"@id":"https://up.test/reg/demo/index.json","count":2,"items":[
        {"@id":"https://up.test/reg/demo/page/a.json","count":64,"lower":"0.1.0","upper":"0.9.0"},
        {"@id":"https://up.test/reg/demo/index.json#page/b","count":1,"lower":"1.0.0",
          "upper":"1.0.0","parent":"https://up.test/reg/demo/index.json","items":[
          {"@id":"https://up.test/reg/demo/1.0.0.json",
            "packageContent":"https://up.test/flat/demo.nupkg",
            "registration":"https://up.test/reg/demo/index.json",
            "catalogEntry":{
              "@id":"https://up.test/catalog/demo.json","id":"Demo","version":"1.0.0+build",
              "listed":true,"published":"2026-01-01T00:00:00Z","tags":["a","b"],
              "packageContent":"https://up.test/flat/demo.nupkg",
              "dependencyGroups":[{"@id":"https://up.test/catalog/demo.json#g",
                "targetFramework":"net10.0","dependencies":[
                  {"@id":"https://up.test/catalog/demo.json#d","id":"Other.Pkg","range":"[1.0.0, )",
                  "registration":"https://up.test/reg/other.pkg/index.json"}]}],
              "deprecation":{"@id":"https://up.test/catalog/demo.json#x","reasons":["Legacy"]},
              "vulnerabilities":[{"advisoryUrl":"https://advisories.test/1","severity":"2"}]}}]}]}
      """;

  private final ObjectNode index = (ObjectNode) new ObjectMapper().readTree(INDEX);

  @Test
  @DisplayName("every link names this repository")
  void links() {
    final var served = NuGetUpstreamRegistrationUtils.toIndex(this.index, "demo", BASE);

    assertThat(served.toString()).doesNotContain("up.test");
    assertThat(served.path("@id").asString()).isEqualTo(REGISTRATION + "/index.json");
    assertThat(served.at("/items/0/@id").asString()).isEqualTo(REGISTRATION + "/page/0.json");
    assertThat(served.at("/items/1/@id").asString()).isEqualTo(REGISTRATION + "/page/1.json");
    assertThat(served.at("/items/1/parent").asString()).isEqualTo(REGISTRATION + "/index.json");

    final var item = served.at("/items/1/items/0");
    assertThat(item.path("@id").asString()).isEqualTo(REGISTRATION + "/1.0.0.json");
    assertThat(item.path("packageContent").asString()).isEqualTo(NUPKG);
    assertThat(item.path("registration").asString()).isEqualTo(REGISTRATION + "/index.json");
    assertThat(item.at("/catalogEntry/packageContent").asString()).isEqualTo(NUPKG);
    assertThat(item.at("/catalogEntry/dependencyGroups/0/dependencies/0/registration").asString())
        .isEqualTo(BASE + "/v3/registration/other.pkg/index.json");
  }

  @Test
  @DisplayName("everything else stays, and a page that is not in the index stays out of it")
  void content() {
    final var served = NuGetUpstreamRegistrationUtils.toIndex(this.index, "demo", BASE);
    final var entry = served.at("/items/1/items/0/catalogEntry");

    assertThat(served.at("/items/0").has("items")).isFalse();
    assertThat(entry.path("version").asString()).isEqualTo("1.0.0+build");
    assertThat(entry.path("tags")).hasSize(2);
    assertThat(entry.at("/deprecation/reasons/0").asString()).isEqualTo("Legacy");
    assertThat(entry.at("/vulnerabilities/0/advisoryUrl").asString())
        .isEqualTo("https://advisories.test/1");
    assertThat(this.index.toString()).contains("https://up.test/reg/demo/index.json");
  }

  @Test
  @DisplayName("a leaf has the catalog entry in it, like that of a published package")
  void leaf() {
    final var page = NuGetUpstreamRegistrationUtils.pagesOf(this.index).path(1);
    final var leaf =
        NuGetUpstreamRegistrationUtils.toLeaf(page, new NuGetPackageFile("demo", "1.0.0"), BASE)
            .orElseThrow();

    assertThat(leaf.toString()).doesNotContain("up.test");
    assertThat(leaf.path("@id").asString()).isEqualTo(REGISTRATION + "/1.0.0.json");
    assertThat(leaf.path("listed").asBoolean()).isTrue();
    assertThat(leaf.path("published").asString()).isEqualTo("2026-01-01T00:00:00Z");
    assertThat(leaf.at("/catalogEntry/id").asString()).isEqualTo("Demo");
    assertThat(
            NuGetUpstreamRegistrationUtils.toLeaf(
                page, new NuGetPackageFile("demo", "2.0.0"), BASE))
        .isEmpty();
  }

  @ParameterizedTest
  @CsvSource({"0.0.9,false", "0.1.0,true", "0.10.0,false", "0.9.0,true", "0.5.0-beta,true"})
  @DisplayName("a page may hold the versions between its first and its last one")
  void range(final String version, final boolean expected) {
    final var page = NuGetUpstreamRegistrationUtils.pagesOf(this.index).path(0);

    assertThat(NuGetUpstreamRegistrationUtils.mayHold(page, version)).isEqualTo(expected);
    assertThat(NuGetUpstreamRegistrationUtils.mayHold(this.index, version)).isTrue();
  }
}
