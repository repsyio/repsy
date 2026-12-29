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

import java.util.List;
import java.util.Objects;
import java.util.stream.StreamSupport;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Finds the resources a proxy repository needs in the service index of an upstream. */
@UtilityClass
class NuGetServiceIndexReader {

  private static final String RESOURCES = "resources";
  private static final String PACKAGE_BASE = "PackageBaseAddress";
  private static final String REGISTRATIONS = "RegistrationsBaseUrl";

  /** The best one first: from 3.6.0 on it has the SemVer 2.0.0 versions, which others leave out. */
  private static final List<String> REGISTRATION_TYPES =
      List.of(REGISTRATIONS + "/3.6.0", REGISTRATIONS + "/Versioned", REGISTRATIONS + "/3.4.0");

  static boolean isServiceIndex(final JsonNode document) {
    return document.path(RESOURCES).isArray();
  }

  static NuGetUpstreamResources read(final JsonNode serviceIndex) {

    final var resources = serviceIndex.path(RESOURCES);
    final var registrations =
        REGISTRATION_TYPES.stream()
            .map(type -> findAddress(resources, type))
            .filter(Objects::nonNull)
            .findFirst()
            .orElseGet(() -> findAddress(resources, REGISTRATIONS));

    return new NuGetUpstreamResources(findAddress(resources, PACKAGE_BASE), registrations);
  }

  private static @Nullable String findAddress(final JsonNode resources, final String type) {

    return StreamSupport.stream(resources.spliterator(), false)
        .filter(resource -> hasType(resource.path("@type"), type))
        .map(resource -> resource.path("@id").asString(""))
        .filter(address -> !address.isEmpty())
        .findFirst()
        .orElse(null);
  }

  /** The type of a resource is a string, or a list of them. */
  private static boolean hasType(final JsonNode actual, final String type) {

    return actual.isArray()
        ? StreamSupport.stream(actual.spliterator(), false).anyMatch(one -> hasType(one, type))
        : isType(actual.asString(""), type);
  }

  /** {@code PackageBaseAddress} names every version of it, {@code <type>/3.6.0} only that one. */
  private static boolean isType(final String actual, final String type) {
    return actual.equals(type) || actual.startsWith(type + "/");
  }
}
