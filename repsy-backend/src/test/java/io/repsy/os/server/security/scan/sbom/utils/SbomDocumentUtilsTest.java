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

import io.repsy.os.server.security.scan.sbom.dtos.SbomDocument;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

@DisplayName("SbomDocumentUtils")
class SbomDocumentUtilsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String CDX =
      "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.6\",\"components\":[{\"name\":\"a\"}]}";
  private static final String STATEMENT =
      "{\"predicateType\":\"https://cyclonedx.org/bom\",\"predicate\":" + CDX + "}";

  @Test
  @DisplayName("each format has its own media type and file ending")
  void mediaTypeAndSuffix() {
    assertThat(SbomDocumentUtils.mediaType("spdx")).isEqualTo("application/spdx+json");
    assertThat(SbomDocumentUtils.mediaType("cyclonedx"))
        .isEqualTo("application/vnd.cyclonedx+json");
    assertThat(SbomDocumentUtils.fileSuffix("spdx")).isEqualTo(".spdx.json");
    assertThat(SbomDocumentUtils.fileSuffix("cyclonedx")).isEqualTo(".cdx.json");
  }

  @Test
  @DisplayName("a plain document is its own SBOM")
  void plainDocument() {
    final var node = MAPPER.readTree(CDX);

    assertThat(SbomDocumentUtils.unwrap(node, MAPPER)).isSameAs(node);
  }

  @Test
  @DisplayName("an in-toto statement carries the SBOM as its predicate")
  void inTotoStatement() {
    final var unwrapped = SbomDocumentUtils.unwrap(MAPPER.readTree(STATEMENT), MAPPER);

    assertThat(unwrapped).isEqualTo(MAPPER.readTree(CDX));
  }

  @Test
  @DisplayName("a DSSE envelope carries the statement base64 encoded")
  void dsseEnvelope() {
    final var payload =
        Base64.getEncoder().encodeToString(STATEMENT.getBytes(StandardCharsets.UTF_8));
    final var envelope =
        MAPPER.readTree(
            "{\"payloadType\":\"application/vnd.in-toto+json\",\"payload\":\"" + payload + "\"}");

    assertThat(SbomDocumentUtils.unwrap(envelope, MAPPER)).isEqualTo(MAPPER.readTree(CDX));
  }

  @Test
  @DisplayName("an envelope whose payload cannot be read is kept as it is")
  void unreadableEnvelope() {
    final var envelope = MAPPER.readTree("{\"payloadType\":\"x\",\"payload\":\"%%%\"}");

    assertThat(SbomDocumentUtils.unwrap(envelope, MAPPER)).isSameAs(envelope);
  }

  @Test
  @DisplayName("CycloneDX is described with its spec version and component count")
  void describesCycloneDx() {
    assertThat(SbomDocumentUtils.describe(MAPPER.readTree(CDX)))
        .contains(new SbomDocument("cyclonedx", "1.6", 1));
  }

  @Test
  @DisplayName("CycloneDX without a spec version is not an SBOM this registry keeps")
  void cycloneDxWithoutSpecVersion() {
    assertThat(SbomDocumentUtils.describe(MAPPER.readTree("{\"bomFormat\":\"CycloneDX\"}")))
        .isEmpty();
  }

  @Test
  @DisplayName("SPDX is described with the version after its prefix")
  void describesSpdx() {
    final var spdx =
        "{\"spdxVersion\":\"SPDX-2.3\",\"packages\":[{\"name\":\"a\"},{\"name\":\"b\"}]}";

    assertThat(SbomDocumentUtils.describe(MAPPER.readTree(spdx)))
        .contains(new SbomDocument("spdx", "2.3", 2));
  }

  @Test
  @DisplayName("other JSON is not an SBOM")
  void otherJson() {
    assertThat(SbomDocumentUtils.describe(MAPPER.readTree("{\"spdxVersion\":\"2.3\"}"))).isEmpty();
    assertThat(SbomDocumentUtils.describe(MAPPER.readTree("{\"name\":\"x\"}"))).isEmpty();
  }

  @Test
  @DisplayName("only the CycloneDX and SPDX predicate types are SBOMs")
  void predicateTypes() {
    assertThat(SbomDocumentUtils.isSbomPredicateType("https://cyclonedx.org/bom/v1.6")).isTrue();
    assertThat(SbomDocumentUtils.isSbomPredicateType("https://SPDX.dev/Document")).isTrue();
    assertThat(SbomDocumentUtils.isSbomPredicateType("https://slsa.dev/provenance/v1")).isFalse();
    assertThat(SbomDocumentUtils.isSbomPredicateType(null)).isFalse();
  }
}
