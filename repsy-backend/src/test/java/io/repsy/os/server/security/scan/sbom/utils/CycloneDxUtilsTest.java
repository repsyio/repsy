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
package io.repsy.os.server.security.scan.sbom.utils;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

@DisplayName("CycloneDxUtils")
class CycloneDxUtilsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  @DisplayName("a document without components has none")
  void noComponents() {
    assertThat(CycloneDxUtils.readComponents(MAPPER.readTree("{\"bomFormat\":\"CycloneDX\"}")))
        .isEmpty();
    assertThat(CycloneDxUtils.readComponents(MAPPER.readTree("{\"components\":{}}"))).isEmpty();
  }

  @Test
  @DisplayName("a component without a name is skipped, its nested ones are kept")
  void namelessComponentIsSkipped() {
    final var components =
        CycloneDxUtils.readComponents(
            MAPPER.readTree(
                "{\"components\":[{\"name\":\" \",\"components\":[{\"name\":\"inner\"}]}]}"));

    assertThat(components).singleElement().satisfies(c -> assertThat(c.name()).isEqualTo("inner"));
  }

  @Test
  @DisplayName("a Maven group is joined with a colon and a finding may name it with a slash")
  void mavenGroup() {
    final var component =
        CycloneDxUtils.readComponents(
                MAPPER.readTree("{\"components\":[{\"group\":\"org.a\",\"name\":\"b\"}]}"))
            .getFirst();

    assertThat(component.name()).isEqualTo("org.a:b");
    assertThat(component.packageNames()).containsExactly("org.a:b", "org.a/b", "b");
    assertThat(component.version()).isNull();
    assertThat(component.purl()).isNull();
    assertThat(component.licenses()).isEmpty();
  }

  @Test
  @DisplayName("licences come from the id, else the name, else the expression, once each")
  void licences() {
    final var component =
        CycloneDxUtils.readComponents(
                MAPPER.readTree(
                    """
                    {"components":[{"name":"x","licenses":[
                      {"license":{"id":"MIT","name":"The MIT"}},
                      {"license":{"name":"Custom"}},
                      {"expression":"A OR B"},
                      {"license":{"id":"MIT"}},
                      {"license":{}}]}]}"""))
            .getFirst();

    assertThat(component.licenses()).containsExactly("MIT", "Custom", "A OR B");
  }
}
