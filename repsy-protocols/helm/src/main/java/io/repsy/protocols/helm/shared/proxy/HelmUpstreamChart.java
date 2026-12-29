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
package io.repsy.protocols.helm.shared.proxy;

import io.repsy.protocols.helm.shared.constants.HelmConstants;
import java.io.IOException;
import org.jspecify.annotations.Nullable;

/**
 * A chart version of an upstream index. It is kept as one line of tab-separated fields, so an index
 * of many megabytes is read and written line by line and never parsed again.
 *
 * @param name The key of the chart in the index
 * @param version The version, empty when the index has one that cannot be served: the upstream has
 *     the name all the same
 * @param digest The algorithm, a colon and the hash in hex, {@code null} when the index has none
 * @param url The address at the upstream, {@code null} when it is not one this repository can read,
 *     such as {@code oci://}
 * @param entry The entry of the index in one line of YAML, whose link names this repository
 */
public record HelmUpstreamChart(
    String name, String version, @Nullable String digest, @Nullable String url, String entry) {

  private static final String SEPARATOR = "\t";
  private static final int FIELDS = 5;
  private static final int URL_FIELD = 3;
  private static final int ENTRY_FIELD = 4;

  /** The archive as the link of the index names it. */
  public String filename() {
    return this.name + "-" + this.version + HelmConstants.TGZ_EXTENSION;
  }

  boolean isListed() {
    return !this.version.isEmpty();
  }

  String toLine() {
    return String.join(
        SEPARATOR, this.name, this.version, text(this.digest), text(this.url), this.entry);
  }

  /**
   * @throws IOException when it is not a line of {@link #toLine()}
   */
  static HelmUpstreamChart parse(final String line) throws IOException {

    final var fields = line.split(SEPARATOR, FIELDS);

    if (fields.length < FIELDS) {
      throw new IOException("The stored index of the upstream has a line that is not a chart");
    }

    return new HelmUpstreamChart(
        fields[0],
        fields[1],
        nullable(fields[2]),
        nullable(fields[URL_FIELD]),
        fields[ENTRY_FIELD]);
  }

  private static String text(final @Nullable String value) {
    return value == null ? "" : value;
  }

  private static @Nullable String nullable(final String value) {
    return value.isEmpty() ? null : value;
  }
}
