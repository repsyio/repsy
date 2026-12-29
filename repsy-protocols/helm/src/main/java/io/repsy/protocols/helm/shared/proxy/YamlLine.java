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
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.DumperOptions.FlowStyle;
import org.yaml.snakeyaml.DumperOptions.ScalarStyle;
import org.yaml.snakeyaml.emitter.Emitter;
import org.yaml.snakeyaml.events.DocumentEndEvent;
import org.yaml.snakeyaml.events.DocumentStartEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.ImplicitTuple;
import org.yaml.snakeyaml.events.MappingEndEvent;
import org.yaml.snakeyaml.events.MappingStartEvent;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.events.SequenceEndEvent;
import org.yaml.snakeyaml.events.SequenceStartEvent;
import org.yaml.snakeyaml.events.StreamEndEvent;
import org.yaml.snakeyaml.events.StreamStartEvent;
import org.yaml.snakeyaml.nodes.NodeId;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.resolver.Resolver;

/** Writes YAML events as one line that means the same, without their tags and anchors. */
@UtilityClass
class YamlLine {

  /** What is no text without quotes, so that quotes would change it. */
  private static final Set<Tag> PLAIN = Set.of(Tag.INT, Tag.FLOAT, Tag.BOOL);

  private static final Pattern WORD = Pattern.compile("[A-Za-z][\\w-]*");
  private static final ImplicitTuple IMPLICIT = new ImplicitTuple(true, true);
  private static final Resolver RESOLVER = new Resolver();

  /**
   * @param mapping The events of a mapping
   * @param linkKey The key of the mapping whose value is replaced
   * @param link The only item of the list it gets
   */
  static String of(final List<Event> mapping, final String linkKey, final String link)
      throws IOException {

    final var line = new StringWriter();
    final var emitter = new Emitter(line, options());
    final var replaced = YamlEvents.valueOf(mapping, linkKey);

    emitter.emit(new StreamStartEvent(null, null));
    emitter.emit(new DocumentStartEvent(null, null, false, null, Map.of()));
    emitter.emit(mappingStart());
    emitAll(emitter, mapping.subList(1, mapping.size() - 1), replaced);
    emitter.emit(text(linkKey));
    emitter.emit(sequenceStart());
    emitter.emit(text(link));
    emitter.emit(new SequenceEndEvent(null, null));
    emitter.emit(new MappingEndEvent(null, null));
    emitter.emit(new DocumentEndEvent(null, null, false));
    emitter.emit(new StreamEndEvent(null, null));

    return line.toString().strip();
  }

  private static DumperOptions options() {

    final var options = new DumperOptions();
    options.setSplitLines(false);
    options.setWidth(Integer.MAX_VALUE);

    return options;
  }

  /**
   * Every event but those of the replaced value and its key, which is the one before it. The value
   * is found by identity: two events are equal when they only read the same.
   */
  @SuppressWarnings("ReferenceEquality")
  private static void emitAll(
      final Emitter emitter, final List<Event> events, final List<Event> replaced)
      throws IOException {

    final @Nullable Event first = replaced.isEmpty() ? null : replaced.getFirst();
    var position = 0;

    while (position < events.size()) {
      if (first != null && position + 1 < events.size() && events.get(position + 1) == first) {
        position += 1 + replaced.size();
      } else {
        emitter.emit(copy(events.get(position)));
        position++;
      }
    }
  }

  private static Event copy(final Event event) {
    return switch (event) {
      case final ScalarEvent scalar -> copy(scalar);
      case final MappingStartEvent _ -> mappingStart();
      case final SequenceStartEvent _ -> sequenceStart();
      default -> event;
    };
  }

  private static ScalarEvent copy(final ScalarEvent scalar) {

    final var value = scalar.getValue();

    if (!scalar.isPlain() || scalar.getTag() != null) {
      return text(value);
    }

    final var tag = RESOLVER.resolve(NodeId.scalar, value, true);

    if (Tag.NULL.equals(tag)) {
      return scalar("null", ScalarStyle.PLAIN);
    }

    return PLAIN.contains(tag) || WORD.matcher(value).matches()
        ? scalar(value, ScalarStyle.PLAIN)
        : text(value);
  }

  /** In double quotes, the only style that keeps every character in one line. */
  private static ScalarEvent text(final String value) {
    return scalar(value, ScalarStyle.DOUBLE_QUOTED);
  }

  private static ScalarEvent scalar(final String value, final ScalarStyle style) {
    return new ScalarEvent(null, null, IMPLICIT, value, null, null, style);
  }

  private static MappingStartEvent mappingStart() {
    return new MappingStartEvent(null, null, true, null, null, FlowStyle.FLOW);
  }

  private static SequenceStartEvent sequenceStart() {
    return new SequenceStartEvent(null, null, true, null, null, FlowStyle.FLOW);
  }
}
