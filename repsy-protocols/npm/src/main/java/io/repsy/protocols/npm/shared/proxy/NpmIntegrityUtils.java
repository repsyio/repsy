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
package io.repsy.protocols.npm.shared.proxy;

import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.experimental.UtilityClass;

/** The checksum a packument gives for the tarball of a version. */
@UtilityClass
class NpmIntegrityUtils {

  /** Strongest first; a client checks the strongest one, too. */
  private static final List<String> ALGORITHMS = List.of("sha512", "sha384", "sha256", "sha1");

  /**
   * The strongest hash of {@code dist.integrity} (Subresource Integrity), or {@code dist.shasum}.
   *
   * @return the algorithm, a colon and the hash in hex; empty when there is no usable one
   */
  static Optional<String> digestOf(final Map<?, ?> dist) {

    final var hashes = Objects.toString(dist.get("integrity"), "").trim().split("\\s+");

    return ALGORITHMS.stream()
        .flatMap(
            algorithm ->
                Arrays.stream(hashes)
                    .filter(hash -> hash.startsWith(algorithm + "-"))
                    .flatMap(hash -> toHex(algorithm, hash).stream()))
        .findFirst()
        .or(() -> shasumOf(dist));
  }

  private static Optional<String> toHex(final String algorithm, final String hash) {

    final var options = hash.indexOf('?');
    final var value = hash.substring(algorithm.length() + 1, options < 0 ? hash.length() : options);

    try {
      return Optional.of(
          algorithm + ":" + HexFormat.of().formatHex(Base64.getDecoder().decode(value)));
    } catch (final IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  private static Optional<String> shasumOf(final Map<?, ?> dist) {

    return dist.get("shasum") instanceof final String shasum && !shasum.isBlank()
        ? Optional.of("sha1:" + shasum.trim())
        : Optional.empty();
  }
}
