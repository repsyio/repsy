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
package io.repsy.protocols.cargo.shared.proxy;

import io.repsy.libs.proxy.upstream.UpstreamUrlUtils;
import java.util.List;
import java.util.Locale;
import lombok.experimental.UtilityClass;

/** The addresses of a Cargo registry: its index files and, from its {@code dl}, its crates. */
@UtilityClass
class CargoDownloadUrlUtils {

  private static final String CRATE = "{crate}";
  private static final String VERSION = "{version}";
  private static final String PREFIX = "{prefix}";
  private static final String LOWER_PREFIX = "{lowerprefix}";
  private static final String CHECKSUM = "{sha256-checksum}";
  private static final List<String> MARKERS =
      List.of(CRATE, VERSION, PREFIX, LOWER_PREFIX, CHECKSUM);

  private static final int SHORT_NAME_LENGTH = 3;
  private static final int PREFIX_PART_LENGTH = 2;

  /** The path of the index file of a crate below the URL of the index. */
  static String indexPathOf(final String crateName) {
    return prefixOf(crateName) + "/" + crateName;
  }

  /** The address of a {@code .crate}; a template without a marker is a base URL, as for cargo. */
  static String expand(
      final String template, final String crateName, final String version, final String checksum) {

    final var full =
        MARKERS.stream().anyMatch(template::contains)
            ? template
            : UpstreamUrlUtils.stripTrailingSlashes(template) + "/{crate}/{version}/download";

    return full.replace(CRATE, crateName)
        .replace(VERSION, version)
        .replace(PREFIX, prefixOf(crateName))
        .replace(LOWER_PREFIX, prefixOf(crateName.toLowerCase(Locale.ROOT)))
        .replace(CHECKSUM, checksum);
  }

  private static String prefixOf(final String crateName) {

    final var length = crateName.length();

    if (length < SHORT_NAME_LENGTH) {
      return String.valueOf(length);
    }

    return length == SHORT_NAME_LENGTH
        ? length + "/" + crateName.charAt(0)
        : crateName.substring(0, PREFIX_PART_LENGTH)
            + "/"
            + crateName.substring(PREFIX_PART_LENGTH, 2 * PREFIX_PART_LENGTH);
  }
}
