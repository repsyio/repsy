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
package io.repsy.protocols.pypi.shared.proxy;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

/** The hashes an index gives for its files. */
@UtilityClass
class PypiHashUtils {

  /** SHA-256 first, because lock files record that one; the weak ones are of old indexes. */
  private static final List<String> ALGORITHMS =
      List.of("sha256", "sha512", "sha384", "sha1", "md5");

  private static final Pattern HEX = Pattern.compile("[0-9a-fA-F]{32,128}");

  /**
   * The preferred hash of a {@code hashes} object.
   *
   * @return the algorithm, a colon and the hash in hex; empty when there is no usable one
   */
  static Optional<String> digestOf(final Map<?, ?> hashes) {

    return ALGORITHMS.stream()
        .filter(
            algorithm ->
                hashes.get(algorithm) instanceof final String hash && HEX.matcher(hash).matches())
        .findFirst()
        .map(algorithm -> algorithm + ":" + hashes.get(algorithm));
  }

  /** The hash of a URL fragment or an attribute: {@code sha256=<hex>}. */
  static Optional<String> digestOf(final String pair) {

    final var separator = pair.indexOf('=');

    return separator < 0
        ? Optional.empty()
        : digestOf(Map.of(pair.substring(0, separator), pair.substring(separator + 1)));
  }
}
