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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Joins the {@code /versions} files of the upstreams with the gems of the repository, line by line
 * while it is read: the file of rubygems.org has tens of megabytes (RPS-2998).
 *
 * <p>The lines of the repository come first, right below the header of the first upstream. An
 * upstream only appends to its file, so the joined file grows at its end too and a client that has
 * the start of it can ask for the rest. A gem of an earlier source hides the lines of a later one.
 */
final class RubyVersionsInputStream extends InputStream {

  private static final String HEADER_END = "---";
  private static final int BUFFER_SIZE = 64 * 1024;

  private final List<InputStream> files;
  private final Iterator<InputStream> remaining;
  private final Set<String> hidden;
  private final Set<String> names = new HashSet<>();
  private @Nullable BufferedReader current;
  private byte[] line;
  private int position;

  /**
   * @param files The files of the upstreams, first wins, not empty; closed with this stream
   * @param localNames The gems the repository holds
   * @param localLines Their lines, each with its line feed
   */
  RubyVersionsInputStream(
      final List<InputStream> files, final Set<String> localNames, final String localLines)
      throws IOException {

    this.files = files;
    this.remaining = files.iterator();
    this.hidden = new HashSet<>(localNames);
    this.line = (this.openNext() + localLines).getBytes(StandardCharsets.ISO_8859_1);
  }

  /**
   * @return The header of the file
   */
  private String openNext() throws IOException {

    this.hidden.addAll(this.names);
    this.names.clear();

    // Every byte is a character, so the bytes of the upstream come out as they went in.
    final var reader =
        new BufferedReader(
            new InputStreamReader(this.remaining.next(), StandardCharsets.ISO_8859_1), BUFFER_SIZE);
    final var header = new StringBuilder();
    String read;

    do {
      read = reader.readLine();
      header.append(read == null ? HEADER_END : read).append('\n');
    } while (read != null && !read.equals(HEADER_END));

    this.current = reader;

    return header.toString();
  }

  @Override
  public int read() throws IOException {

    final var single = new byte[1];

    return this.read(single, 0, 1) == -1 ? -1 : Byte.toUnsignedInt(single[0]);
  }

  @Override
  public int read(final byte[] buffer, final int offset, final int length) throws IOException {

    var copied = 0;

    while (copied < length && this.hasLine()) {
      final var count = Math.min(length - copied, this.line.length - this.position);

      System.arraycopy(this.line, this.position, buffer, offset + copied, count);
      this.position += count;
      copied += count;
    }

    return copied == 0 && length > 0 ? -1 : copied;
  }

  private boolean hasLine() throws IOException {

    while (this.position == this.line.length && this.current != null) {
      this.nextLine(this.current);
    }

    return this.position < this.line.length;
  }

  private void nextLine(final BufferedReader reader) throws IOException {

    final var read = reader.readLine();

    if (read != null) {
      this.take(read);
    } else if (this.remaining.hasNext()) {
      this.openNext();
    } else {
      this.current = null;
    }
  }

  private void take(final String read) {

    final var end = read.indexOf(' ');

    if (end < 0) {
      return;
    }

    final var name = read.substring(0, end);

    if (!RubyGemNameUtils.isName(name) || this.hidden.contains(name)) {
      return;
    }

    if (this.remaining.hasNext()) {
      this.names.add(name);
    }

    this.line = (read + "\n").getBytes(StandardCharsets.ISO_8859_1);
    this.position = 0;
  }

  @Override
  public void close() throws IOException {
    closeAll(this.files);
  }

  /** Closes every stream, also when one of them fails. */
  static void closeAll(final List<InputStream> streams) throws IOException {

    @Nullable IOException failure = null;

    for (final var stream : streams) {
      try {
        stream.close();
      } catch (final IOException e) {
        failure = e;
      }
    }

    if (failure != null) {
      throw failure;
    }
  }
}
