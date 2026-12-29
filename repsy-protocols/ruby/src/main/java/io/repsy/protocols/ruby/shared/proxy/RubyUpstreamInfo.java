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
package io.repsy.protocols.ruby.shared.proxy;

import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The compact index file {@code /info/<gem>} of an upstream.
 *
 * @param gemName The gem it lists
 * @param upstreamUrl The URL of the upstream it is of
 * @param content The file as the upstream wrote it
 */
public record RubyUpstreamInfo(String gemName, String upstreamUrl, String content) {

  private static final Pattern CHECKSUM = Pattern.compile("[|,]checksum:([0-9a-fA-F]{64})(?:,|$)");

  /** What {@link #toText} wrote: the URL of the upstream on the first line, then the file. */
  public static RubyUpstreamInfo parse(final String gemName, final String text) {

    final var end = text.indexOf('\n');

    return end < 0
        ? new RubyUpstreamInfo(gemName, text, "")
        : new RubyUpstreamInfo(gemName, text.substring(0, end), text.substring(end + 1));
  }

  /** The form it is cached in. */
  public String toText() {
    return this.upstreamUrl + "\n" + this.content;
  }

  /**
   * The version a file belongs to.
   *
   * @param fullName {@code <name>-<version>[-<platform>]}
   */
  public Optional<RubyUpstreamGem> findGem(final String fullName) {

    final var prefix = this.gemName + "-";

    if (!fullName.startsWith(prefix)) {
      return Optional.empty();
    }

    final var version = fullName.substring(prefix.length()) + " ";

    return this.content
        .lines()
        .filter(line -> line.startsWith(version))
        .findFirst()
        .map(line -> new RubyUpstreamGem(this.gemName, this.upstreamUrl, fullName, digestOf(line)));
  }

  private static @Nullable String digestOf(final String line) {

    final var matcher = CHECKSUM.matcher(line);

    return matcher.find() ? "sha256:" + matcher.group(1) : null;
  }
}
