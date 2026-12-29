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

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.events.AliasEvent;
import org.yaml.snakeyaml.events.CollectionEndEvent;
import org.yaml.snakeyaml.events.CollectionStartEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.reader.UnicodeReader;

/** A YAML document that is not trusted, read event by event within limits. */
final class YamlEvents {

  /** Helm never writes an alias, and a few of them can stand for any amount of data. */
  private static final String ALIAS = "The index of the upstream has a YAML alias";

  private static final int MAX_DEPTH = 50;

  /** The most characters of one chart version, whose keys and values count at least a few each. */
  private static final int MAX_ENTRY_SIZE = 4 * 1024 * 1024;

  private static final int EVENT_SIZE = 16;

  private final Iterator<Event> events;

  YamlEvents(final InputStream content) {

    final var options = new LoaderOptions();
    options.setCodePointLimit(Integer.MAX_VALUE); // The stream is bounded.
    this.events = new Yaml(options).parse(new UnicodeReader(content)).iterator();
  }

  /** The start of the stream and of the document. */
  void startDocument() throws IOException {
    this.next();
    this.next();
  }

  /** Reads to the end, or a stream that broke off would go unnoticed. */
  void finish() throws IOException {
    while (this.events.hasNext()) {
      this.next();
    }
  }

  Event next() throws IOException {

    if (!this.events.hasNext()) {
      throw new IOException("The index of the upstream has no more content");
    }

    final var event = this.events.next();

    if (event instanceof AliasEvent) {
      throw new IOException(ALIAS);
    }

    return event;
  }

  /** The next key of the mapping that is read, {@code null} at its end. */
  @Nullable String nextKey() throws IOException {

    final var event = this.next();

    if (event instanceof final ScalarEvent key) {
      return key.getValue();
    }

    if (event.is(Event.ID.MappingEnd)) {
      return null;
    }

    throw new IOException("The index of the upstream has a key that is no text");
  }

  /** Reads the rest of the value that started with {@code first}. */
  void skip(final Event first) throws IOException {

    var depth = depthAfter(0, first);

    while (depth > 0) {
      depth = depthAfter(depth, this.next());
    }
  }

  /** The value that starts with {@code first}, whole. */
  List<Event> collect(final Event first) throws IOException {

    final var value = new ArrayList<Event>();
    var depth = depthAfter(0, first);
    var size = sizeOf(first);
    value.add(first);

    while (depth > 0) {
      final var event = this.next();
      depth = depthAfter(depth, event);
      size += sizeOf(event);
      value.add(event);

      if (depth > MAX_DEPTH || size > MAX_ENTRY_SIZE) {
        throw new IOException("The index of the upstream has an entry that is too large");
      }
    }

    return value;
  }

  private static int sizeOf(final Event event) {
    return EVENT_SIZE
        + (event instanceof final ScalarEvent scalar ? scalar.getValue().length() : 0);
  }

  private static int depthAfter(final int depth, final Event event) {

    if (event instanceof CollectionStartEvent) {
      return depth + 1;
    }

    return event instanceof CollectionEndEvent ? depth - 1 : depth;
  }

  /** The events of the value of a key of a mapping, empty when the mapping does not have it. */
  static List<Event> valueOf(final List<Event> mapping, final String key) {

    var position = 1;

    while (position < mapping.size() - 1) {
      final var end = endOfValue(mapping, endOfValue(mapping, position));

      if (mapping.get(position) instanceof final ScalarEvent scalar
          && scalar.getValue().equals(key)) {
        return mapping.subList(endOfValue(mapping, position), end);
      }

      position = end;
    }

    return List.of();
  }

  /** The position after the value that starts at {@code start}. */
  private static int endOfValue(final List<Event> events, final int start) {

    var position = start;
    var depth = 0;

    do {
      depth = depthAfter(depth, events.get(position));
      position++;
    } while (depth > 0);

    return position;
  }
}
