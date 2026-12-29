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

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * The charts of an upstream index as {@link HelmUpstreamClient#fetchIndex} wrote it, read one by
 * one. A chart name belongs to the repository or to the first upstream that has it, with every
 * version, so the indexes of a repository are read in the order of its upstreams with one set of
 * names.
 */
public final class HelmUpstreamIndex implements Closeable {

  private final BufferedReader lines;
  private final Set<String> taken;
  private final Set<String> own = new HashSet<>();

  /**
   * @param content The stored index; closed with this object
   * @param taken The names the repository and the upstreams before this one have; those of this
   *     index are added once it was read to its end
   */
  public HelmUpstreamIndex(final InputStream content, final Set<String> taken) throws IOException {

    this.taken = taken;

    try {
      this.lines =
          new BufferedReader(
              new InputStreamReader(new GZIPInputStream(content), StandardCharsets.UTF_8));
    } catch (final IOException e) {
      content.close();
      throw e;
    }
  }

  /** The next chart version this upstream answers for, empty at the end of the index. */
  public Optional<HelmUpstreamChart> next() throws IOException {

    var line = this.lines.readLine();

    while (line != null) {
      final var chart = HelmUpstreamChart.parse(line);

      if (!this.taken.contains(chart.name())) {
        this.own.add(chart.name());

        if (chart.isListed()) {
          return Optional.of(chart);
        }
      }

      line = this.lines.readLine();
    }

    this.taken.addAll(this.own);

    return Optional.empty();
  }

  /** The chart version whose archive has that name, empty when this upstream has none. */
  public Optional<HelmUpstreamChart> find(final String filename) throws IOException {

    var chart = this.next();

    while (chart.isPresent() && !chart.get().filename().equals(filename)) {
      chart = this.next();
    }

    return chart;
  }

  @Override
  public void close() throws IOException {
    this.lines.close();
  }
}
