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

import io.repsy.os.server.security.scan.sbom.dtos.SbomComponent;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Reads the packages of an SPDX JSON document as components (RPS-2816). */
@UtilityClass
public class SpdxUtils {

  /** What SPDX writes when it does not know or does not say. */
  private static final Set<String> NO_VALUE = Set.of("NOASSERTION", "NONE");

  private static final String PURL_TYPE = "purl";

  /**
   * The packages of the document, in document order. The package the document describes is one of
   * them, as SPDX lists it with the others.
   */
  public static List<SbomComponent> readComponents(final JsonNode document) {
    final var components = new ArrayList<SbomComponent>();
    final var packages = document.path("packages");

    if (!packages.isArray()) {
      return components;
    }

    for (final var node : packages) {
      final var name = value(node, "name");

      if (name != null) {
        components.add(toComponent(node, name));
      }
    }

    return components;
  }

  private static SbomComponent toComponent(final JsonNode node, final String name) {
    final var purpose = value(node, "primaryPackagePurpose");

    return new SbomComponent(
        name,
        Set.of(name),
        value(node, "versionInfo"),
        purl(node.path("externalRefs")),
        purpose == null ? null : purpose.toLowerCase(Locale.ROOT).replace('_', '-'),
        licenses(node));
  }

  private static @Nullable String purl(final JsonNode refs) {
    if (!refs.isArray()) {
      return null;
    }

    for (final var ref : refs) {
      if (PURL_TYPE.equals(value(ref, "referenceType"))) {
        return value(ref, "referenceLocator");
      }
    }

    return null;
  }

  private static List<String> licenses(final JsonNode node) {
    final var licenses = new LinkedHashSet<String>();

    for (final var field : List.of("licenseConcluded", "licenseDeclared")) {
      final var license = value(node, field);

      if (license != null) {
        licenses.add(license);
      }
    }

    return List.copyOf(licenses);
  }

  private static @Nullable String value(final JsonNode node, final String field) {
    final var value = SbomDocumentUtils.text(node, field);

    return value == null || NO_VALUE.contains(value) ? null : value;
  }
}
