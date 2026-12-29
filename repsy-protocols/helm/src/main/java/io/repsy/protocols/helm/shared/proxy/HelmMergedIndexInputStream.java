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

import io.repsy.protocols.helm.shared.index.HelmIndexYaml;
import io.repsy.protocols.helm.shared.index.dtos.HelmIndexInfo;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The {@code index.yaml} of a proxy repository: its own charts, then those of the upstreams, put
 * together while it is read.
 */
public final class HelmMergedIndexInputStream extends InputStream {

  private final List<HelmUpstreamIndex> upstreams;
  private byte[] chunk;
  private int position;
  private int current;
  private @Nullable String lastName;
  private Optional<HelmUpstreamChart> next;

  /**
   * @param own The index of the repository
   * @param upstreams The indexes of the upstreams in their order, which share the set of the names
   *     the repository has; closed with this stream
   */
  public HelmMergedIndexInputStream(
      final HelmIndexInfo own, final List<HelmUpstreamIndex> upstreams) throws IOException {

    this.upstreams = List.copyOf(upstreams);
    this.next = this.nextChart();
    this.chunk =
        bytes(this.next.isPresent() ? HelmIndexYaml.writeOpen(own) : HelmIndexYaml.write(own));
  }

  private Optional<HelmUpstreamChart> nextChart() throws IOException {

    while (this.current < this.upstreams.size()) {
      final var chart = this.upstreams.get(this.current).next();

      if (chart.isPresent()) {
        return chart;
      }

      this.current++;
    }

    return Optional.empty();
  }

  /** The versions of a chart are next to each other, so its name is written before the first. */
  private String write(final HelmUpstreamChart chart) {

    final var item = HelmIndexYaml.item(chart.entry());

    if (chart.name().equals(this.lastName)) {
      return item;
    }

    this.lastName = chart.name();

    return HelmIndexYaml.key(chart.name()) + item;
  }

  private static byte[] bytes(final String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private boolean isAtEnd() throws IOException {

    if (this.position < this.chunk.length) {
      return false;
    }

    if (this.next.isEmpty()) {
      return true;
    }

    this.chunk = bytes(this.write(this.next.get()));
    this.position = 0;
    this.next = this.nextChart();

    return false;
  }

  @Override
  public int read() throws IOException {
    return this.isAtEnd() ? -1 : Byte.toUnsignedInt(this.chunk[this.position++]);
  }

  @Override
  public int read(final byte[] buffer, final int offset, final int length) throws IOException {

    if (length == 0) {
      return 0;
    }

    if (this.isAtEnd()) {
      return -1;
    }

    final var count = Math.min(length, this.chunk.length - this.position);
    System.arraycopy(this.chunk, this.position, buffer, offset, count);
    this.position += count;

    return count;
  }

  @Override
  public void close() throws IOException {
    for (final var upstream : this.upstreams) {
      upstream.close();
    }
  }
}
