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

import io.repsy.os.server.security.scan.sbom.dtos.SbomDocument;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Recognises an SBOM document (RPS-2816): CycloneDX JSON or SPDX JSON, bare or wrapped in an
 * in-toto statement (a BuildKit attestation layer) or in a DSSE envelope around one (a cosign
 * attestation).
 */
@UtilityClass
public class SbomDocumentUtils {

  public static final String CYCLONEDX = "cyclonedx";
  public static final String SPDX = "spdx";

  private static final String PREDICATE = "predicate";
  private static final String SPDX_VERSION_PREFIX = "SPDX-";

  /** The media type a document of the format is served as. */
  public static String mediaType(final String format) {
    return SPDX.equals(format) ? "application/spdx+json" : "application/vnd.cyclonedx+json";
  }

  /** The file name ending of a document of the format. */
  public static String fileSuffix(final String format) {
    return SPDX.equals(format) ? ".spdx.json" : ".cdx.json";
  }

  /**
   * The SBOM document in {@code node}: the node itself, the predicate of an in-toto statement, or
   * the predicate of the statement in a DSSE envelope.
   */
  public static JsonNode unwrap(final JsonNode node, final ObjectMapper objectMapper) {
    final var payload = text(node, "payload");

    if (payload != null && node.has("payloadType")) {
      try {
        final var statement =
            objectMapper.readTree(
                new String(Base64.getDecoder().decode(payload), StandardCharsets.UTF_8));
        return unwrap(statement, objectMapper);
      } catch (final IllegalArgumentException | JacksonException exception) {
        return node;
      }
    }

    final var predicate = node.path(PREDICATE);

    return node.has("predicateType") && predicate.isObject() ? predicate : node;
  }

  /** What the document is, or empty when it is neither CycloneDX nor SPDX JSON. */
  public static Optional<SbomDocument> describe(final JsonNode document) {
    if ("CycloneDX".equals(text(document, "bomFormat"))) {
      final var specVersion = text(document, "specVersion");

      return specVersion == null
          ? Optional.empty()
          : Optional.of(
              new SbomDocument(
                  CYCLONEDX, specVersion, CycloneDxUtils.readComponents(document).size()));
    }

    final var spdxVersion = text(document, "spdxVersion");

    if (spdxVersion != null && spdxVersion.startsWith(SPDX_VERSION_PREFIX)) {
      return Optional.of(
          new SbomDocument(
              SPDX,
              spdxVersion.substring(SPDX_VERSION_PREFIX.length()),
              SpdxUtils.readComponents(document).size()));
    }

    return Optional.empty();
  }

  /** Whether an in-toto predicate type names an SBOM format this registry keeps. */
  public static boolean isSbomPredicateType(final @Nullable String predicateType) {
    if (predicateType == null) {
      return false;
    }

    final var type = predicateType.toLowerCase(Locale.ROOT);

    return type.startsWith("https://cyclonedx.org/bom")
        || type.startsWith("https://spdx.dev/document");
  }

  static @Nullable String text(final JsonNode node, final String field) {
    final var value = node.path(field);

    return value.isString() && !value.asString().isBlank() ? value.asString() : null;
  }
}
