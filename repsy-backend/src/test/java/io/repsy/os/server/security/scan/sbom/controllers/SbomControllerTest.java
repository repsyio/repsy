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
package io.repsy.os.server.security.scan.sbom.controllers;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

@DisplayName("SbomController")
class SbomControllerTest {

  @Test
  @DisplayName("the file name keeps letters, digits, dot and dash and replaces the rest")
  void fileName() {
    assertThat(SbomController.fileName("org.a:b", "1.0+build/1", "cyclonedx"))
        .isEqualTo("org.a_b-1.0_build_1.cdx.json");
    assertThat(SbomController.fileName("lib", "2.0", "spdx")).isEqualTo("lib-2.0.spdx.json");
  }

  @Test
  @DisplayName("a download is application/json when Accept asks for it and not for the SBOM type")
  void responseTypeIsJsonWhenAsked() {
    assertThat(SbomController.responseType("cyclonedx", "application/json"))
        .isEqualTo(MediaType.APPLICATION_JSON);
    assertThat(SbomController.responseType("spdx", "application/json, text/plain;q=0.5"))
        .isEqualTo(MediaType.APPLICATION_JSON);
  }

  @Test
  @DisplayName(
      "a download keeps the SBOM type without Accept, for a wildcard or when it is asked for")
  void responseTypeKeepsTheSbomType() {
    final var cycloneDx = MediaType.parseMediaType("application/vnd.cyclonedx+json");

    assertThat(SbomController.responseType("cyclonedx", null)).isEqualTo(cycloneDx);
    assertThat(SbomController.responseType("cyclonedx", " ")).isEqualTo(cycloneDx);
    assertThat(SbomController.responseType("cyclonedx", "*/*")).isEqualTo(cycloneDx);
    assertThat(
            SbomController.responseType(
                "cyclonedx", "application/vnd.cyclonedx+json, application/json"))
        .isEqualTo(cycloneDx);
    assertThat(SbomController.responseType("spdx", "application/spdx+json"))
        .isEqualTo(MediaType.parseMediaType("application/spdx+json"));
  }

  @Test
  @DisplayName("a malformed Accept keeps the SBOM type")
  void responseTypeIgnoresAMalformedAccept() {
    assertThat(SbomController.responseType("cyclonedx", "not a media type"))
        .isEqualTo(MediaType.parseMediaType("application/vnd.cyclonedx+json"));
  }
}
