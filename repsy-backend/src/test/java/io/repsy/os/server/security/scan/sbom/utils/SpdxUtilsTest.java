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

@DisplayName("SpdxUtils")
class SpdxUtilsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  @DisplayName("a document without packages has no components")
  void noPackages() {
    assertThat(SpdxUtils.readComponents(MAPPER.readTree("{\"spdxVersion\":\"SPDX-2.3\"}")))
        .isEmpty();
    assertThat(SpdxUtils.readComponents(MAPPER.readTree("{\"packages\":{}}"))).isEmpty();
  }

  @Test
  @DisplayName("a package without a name is skipped")
  void namelessPackage() {
    final var components =
        SpdxUtils.readComponents(
            MAPPER.readTree("{\"packages\":[{\"versionInfo\":\"1\"},{\"name\":\"b\"}]}"));

    assertThat(components).singleElement().satisfies(c -> assertThat(c.name()).isEqualTo("b"));
  }

  @Test
  @DisplayName("a package gives its version, purl, purpose and licences")
  void fullPackage() {
    final var component =
        SpdxUtils.readComponents(
                MAPPER.readTree(
                    """
                    {"packages":[{"name":"lodash","versionInfo":"4.17.21",
                      "primaryPackagePurpose":"OPERATING_SYSTEM",
                      "licenseConcluded":"MIT","licenseDeclared":"MIT",
                      "externalRefs":[{"referenceType":"cpe23Type","referenceLocator":"cpe"},
                        {"referenceType":"purl","referenceLocator":"pkg:npm/lodash@4.17.21"}]}]}
                    """))
            .getFirst();

    assertThat(component.name()).isEqualTo("lodash");
    assertThat(component.packageNames()).containsExactly("lodash");
    assertThat(component.version()).isEqualTo("4.17.21");
    assertThat(component.purl()).isEqualTo("pkg:npm/lodash@4.17.21");
    assertThat(component.type()).isEqualTo("operating-system");
    assertThat(component.licenses()).containsExactly("MIT");
  }

  @Test
  @DisplayName("NOASSERTION and NONE are no value")
  void noAssertion() {
    final var component =
        SpdxUtils.readComponents(
                MAPPER.readTree(
                    """
                    {"packages":[{"name":"a","versionInfo":"NOASSERTION",
                      "licenseConcluded":"NONE","licenseDeclared":"Apache-2.0",
                      "externalRefs":[{"referenceType":"cpe23Type","referenceLocator":"cpe"}]}]}
                    """))
            .getFirst();

    assertThat(component.version()).isNull();
    assertThat(component.purl()).isNull();
    assertThat(component.type()).isNull();
    assertThat(component.licenses()).containsExactly("Apache-2.0");
  }
}
