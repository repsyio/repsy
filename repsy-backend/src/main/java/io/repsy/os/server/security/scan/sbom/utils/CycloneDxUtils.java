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
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Reads the components of a CycloneDX JSON document (RPS-2815). */
@UtilityClass
public class CycloneDxUtils {

  private static final String COMPONENTS = "components";
  private static final String LICENSE = "license";

  /**
   * The components of the document, nested ones included, in document order. The {@code metadata}
   * component, which is the SBOM's subject, is not one of them.
   */
  public static List<SbomComponent> readComponents(final JsonNode document) {
    final var components = new ArrayList<SbomComponent>();
    collect(document.path(COMPONENTS), components);

    return components;
  }

  private static void collect(final JsonNode nodes, final List<SbomComponent> into) {
    if (!nodes.isArray()) {
      return;
    }

    for (final var node : nodes) {
      final var name = text(node, "name");

      if (name != null) {
        into.add(toComponent(node, name));
      }

      collect(node.path(COMPONENTS), into);
    }
  }

  private static SbomComponent toComponent(final JsonNode node, final String name) {
    final var group = text(node, "group");
    final var packageNames = new LinkedHashSet<String>();
    final String fullName;

    if (group == null) {
      fullName = name;
    } else if (group.startsWith("@")) {
      fullName = group + "/" + name;
      packageNames.add(fullName);
    } else {
      fullName = group + ":" + name;
      packageNames.add(fullName);
      packageNames.add(group + "/" + name);
    }

    packageNames.add(name);

    return new SbomComponent(
        fullName,
        packageNames,
        text(node, "version"),
        text(node, "purl"),
        text(node, "type"),
        licenses(node.path("licenses")));
  }

  private static List<String> licenses(final JsonNode nodes) {
    final var licenses = new ArrayList<String>();

    if (!nodes.isArray()) {
      return licenses;
    }

    for (final var node : nodes) {
      final var expression = text(node, "expression");
      final var license = node.path(LICENSE);
      final var value =
          expression != null
              ? expression
              : firstNonNull(text(license, "id"), text(license, "name"));

      if (value != null && !licenses.contains(value)) {
        licenses.add(value);
      }
    }

    return licenses;
  }

  private static @Nullable String firstNonNull(
      final @Nullable String first, final @Nullable String second) {
    return first != null ? first : second;
  }

  private static @Nullable String text(final JsonNode node, final String field) {
    final var value = node.path(field);

    return value.isString() && !value.asString().isBlank() ? value.asString() : null;
  }
}
