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

import io.repsy.libs.proxy.upstream.UpstreamUrlUtils;
import io.repsy.protocols.helm.shared.constants.HelmConstants;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.MappingStartEvent;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.events.SequenceStartEvent;

/**
 * Turns the {@code index.yaml} of an upstream into {@link HelmUpstreamChart} lines. It reads the
 * YAML as a stream of events and holds one chart version at a time, and never builds an object out
 * of it, so neither the size of an index nor a tag in it matters.
 */
final class HelmIndexReader {

  /** What a name and a version may be to be part of a link, a line and a YAML key. */
  private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9][\\w.+-]*");

  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
  private static final Set<String> SCHEMES = Set.of("http", "https");

  private final YamlEvents events;
  private final URI base;
  private final Writer out;
  private final Set<String> names = new HashSet<>();
  private boolean versioned;

  private HelmIndexReader(final InputStream content, final URI base, final Writer out) {
    this.events = new YamlEvents(content);
    this.base = base;
    this.out = out;
  }

  /**
   * @param content The {@code index.yaml}
   * @param base The URL of the upstream with a slash at its end, which its links are relative to
   * @param out Gets a line for every chart version, those of a chart next to each other
   * @throws IOException when it cannot be read to its end, or is not the index of a Helm repository
   */
  static void read(final InputStream content, final URI base, final Writer out) throws IOException {

    try {
      new HelmIndexReader(content, base, out).readIndex();
    } catch (final YAMLException e) {
      throw new IOException("The index of the upstream is not readable", e);
    }
  }

  private void readIndex() throws IOException {

    this.events.startDocument();

    if (!(this.events.next() instanceof MappingStartEvent)) {
      throw new IOException("The upstream does not answer the index of a Helm repository");
    }

    for (var key = this.events.nextKey(); key != null; key = this.events.nextKey()) {
      this.readField(key);
    }

    this.events.finish();

    if (!this.versioned) {
      throw new IOException("The index of the upstream has no apiVersion");
    }
  }

  private void readField(final String key) throws IOException {

    final var value = this.events.next();

    if ("entries".equals(key) && value instanceof MappingStartEvent) {
      for (var name = this.events.nextKey(); name != null; name = this.events.nextKey()) {
        this.readVersions(name);
      }

      return;
    }

    this.versioned |= "apiVersion".equals(key);
    this.events.skip(value);
  }

  private void readVersions(final String name) throws IOException {

    final var value = this.events.next();

    if (!(value instanceof SequenceStartEvent)
        || !SAFE.matcher(name).matches()
        || !this.names.add(name)) {
      this.events.skip(value);
      return;
    }

    for (var item = this.events.next(); !item.is(Event.ID.SequenceEnd); item = this.events.next()) {
      if (item instanceof MappingStartEvent) {
        this.readVersion(name, this.events.collect(item));
      } else {
        this.events.skip(item);
      }
    }
  }

  private void readVersion(final String name, final List<Event> mapping) throws IOException {

    final var version = scalarOf(mapping, "version");
    final var chart =
        version != null && SAFE.matcher(version).matches()
            ? this.chartOf(name, version, mapping)
            : new HelmUpstreamChart(name, "", null, null, "");

    this.out.write(chart.toLine());
    this.out.write('\n');
  }

  private HelmUpstreamChart chartOf(
      final String name, final String version, final List<Event> mapping) throws IOException {

    final var link =
        HelmConstants.CHARTS_PATH + "/" + name + "-" + version + HelmConstants.TGZ_EXTENSION;

    return new HelmUpstreamChart(
        name,
        version,
        digestOf(scalarOf(mapping, "digest")),
        this.addressOf(YamlEvents.valueOf(mapping, "urls")),
        YamlLine.of(mapping, "urls", link));
  }

  private static @Nullable String scalarOf(final List<Event> mapping, final String key) {
    return YamlEvents.valueOf(mapping, key).stream()
        .limit(1)
        .filter(ScalarEvent.class::isInstance)
        .map(event -> ((ScalarEvent) event).getValue())
        .findFirst()
        .orElse(null);
  }

  /** Helm writes the hash without its algorithm. Anything else than a SHA-256 is no check. */
  private static @Nullable String digestOf(final @Nullable String value) {

    if (value == null) {
      return null;
    }

    final var lower = value.toLowerCase(Locale.ROOT);
    final var hash =
        lower.startsWith(HelmConstants.SHA256_PREFIX)
            ? lower.substring(HelmConstants.SHA256_PREFIX.length())
            : lower;

    return SHA256.matcher(hash).matches() ? HelmConstants.SHA256_PREFIX + hash : null;
  }

  /** The first link that is an HTTP address, resolved as Helm does it. */
  private @Nullable String addressOf(final List<Event> urls) {

    return urls.stream()
        .filter(ScalarEvent.class::isInstance)
        .map(url -> this.resolve(((ScalarEvent) url).getValue()))
        .flatMap(Optional::stream)
        .findFirst()
        .orElse(null);
  }

  private Optional<String> resolve(final String url) {

    try {
      final var address = this.base.resolve(UpstreamUrlUtils.parse(url));

      return address.getHost() != null
              && SCHEMES.contains(String.valueOf(address.getScheme()).toLowerCase(Locale.ROOT))
          ? Optional.of(address.toString())
          : Optional.empty();
    } catch (final IOException _) {
      return Optional.empty();
    }
  }
}
