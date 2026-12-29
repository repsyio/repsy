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

/**
 * The index of a crate, as an upstream wrote it.
 *
 * @param downloadTemplate The {@code dl} of the {@code config.json} of that upstream, without white
 *     space
 * @param content One JSON line per version
 */
public record CargoUpstreamIndex(String downloadTemplate, String content) {

  /** What {@link #toText} wrote: the download template on the first line, then the index. */
  public static CargoUpstreamIndex parse(final String text) {

    final var end = text.indexOf('\n');

    return end < 0
        ? new CargoUpstreamIndex(text, "")
        : new CargoUpstreamIndex(text.substring(0, end), text.substring(end + 1));
  }

  /** The form it is cached in. */
  public String toText() {
    return this.downloadTemplate + "\n" + this.content;
  }
}
