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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.protocols.helm.shared.index.dtos.HelmIndexEntryInfo;
import io.repsy.protocols.helm.shared.index.dtos.HelmIndexInfo;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

@DisplayName("The index of a Helm proxy repository")
class HelmMergedIndexInputStreamTest {

  private final AtomicInteger closed = new AtomicInteger();

  private static HelmIndexInfo own(final String... names) {
    final var entries = new LinkedHashMap<String, List<HelmIndexEntryInfo>>();
    for (final var name : names) {
      entries.put(
          name,
          List.of(
              HelmIndexEntryInfo.builder()
                  .name(name)
                  .version("5.0.0")
                  .digest("sha256:x")
                  .urls(List.of("charts/" + name + "-5.0.0.tgz"))
                  .created("2026-01-01T00:00:00Z")
                  .build()));
    }
    return HelmIndexInfo.builder()
        .apiVersion("v1")
        .generated("2026-01-01T00:00:00Z")
        .entries(entries)
        .build();
  }

  private static InputStream stored(final String... charts) throws IOException {
    final var bytes = new ByteArrayOutputStream();
    try (var gzip = new GZIPOutputStream(bytes)) {
      for (final var chart : charts) {
        final var name = chart.substring(0, chart.indexOf(':'));
        final var version = chart.substring(chart.indexOf(':') + 1);
        final var line =
            new HelmUpstreamChart(
                    name, version, null, null, "{version: \"" + version + "\", note: \"é\"}")
                .toLine();
        gzip.write((line + "\n").getBytes(StandardCharsets.UTF_8));
      }
    }
    return new ByteArrayInputStream(bytes.toByteArray());
  }

  private HelmUpstreamIndex index(final Set<String> taken, final String... charts)
      throws IOException {
    final var content = stored(charts);
    return new HelmUpstreamIndex(
        new FilterInputStream(content) {
          @Override
          public void close() throws IOException {
            HelmMergedIndexInputStreamTest.this.closed.incrementAndGet();
            super.close();
          }
        },
        taken);
  }

  private static Map<String, List<Map<String, Object>>> entriesOf(final String yaml) {
    final Map<String, Object> root = new Yaml().load(yaml);
    assertThat(root).containsEntry("apiVersion", "v1").containsKey("generated");
    @SuppressWarnings("unchecked")
    final var entries = (Map<String, List<Map<String, Object>>>) root.get("entries");
    return entries;
  }

  private static List<Object> versionsOf(
      final Map<String, List<Map<String, Object>>> entries, final String name) {
    return entries.get(name).stream().map(entry -> entry.get("version")).toList();
  }

  @Test
  @DisplayName("a name belongs to the repository, then to the first upstream that has it")
  void merges() throws IOException {
    final var taken = new HashSet<>(Set.of("own"));
    final var first = this.index(taken, "own:1.0.0", "web:1.0.0", "web:0.9.0", "true:1.0.0");
    final var second = this.index(taken, "web:7.0.0", "db:2.0.0", "own:9.0.0");
    final String yaml;

    try (var merged = new HelmMergedIndexInputStream(own("own"), List.of(first, second))) {
      yaml = new String(merged.readAllBytes(), StandardCharsets.UTF_8);
    }

    final var entries = entriesOf(yaml);
    assertThat(entries).containsOnlyKeys("own", "web", "true", "db");
    assertThat(versionsOf(entries, "own")).containsExactly("5.0.0");
    assertThat(versionsOf(entries, "web")).containsExactly("1.0.0", "0.9.0");
    assertThat(entries.get("db").getFirst()).containsEntry("note", "é");
    assertThat(this.closed).hasValue(2);
  }

  @ParameterizedTest(name = "upstream charts: {0}")
  @ValueSource(booleans = {true, false})
  @DisplayName("a repository without charts of its own is read byte by byte")
  void withoutOwnCharts(final boolean charts) throws IOException {
    final var index =
        charts ? this.index(new HashSet<>(), "web:1.0.0") : this.index(new HashSet<>());
    final var yaml = new ByteArrayOutputStream();

    try (var merged = new HelmMergedIndexInputStream(own(), List.of(index))) {
      assertThat(merged.read(new byte[0], 0, 0)).isZero();
      for (var next = merged.read(); next != -1; next = merged.read()) {
        yaml.write(next);
      }
    }

    assertThat(entriesOf(yaml.toString(StandardCharsets.UTF_8)).keySet())
        .isEqualTo(charts ? Set.of("web") : Set.of());
  }

  @Test
  @DisplayName("an archive is found by its whole name, but not one of a name somebody else has")
  void finds() throws IOException {
    final var taken = new HashSet<>(Set.of("own"));

    try (var index = this.index(taken, "own:1.0.0", "web-app:1.0.0-rc-1", "web:", "db:2.0.0")) {
      assertThat(index.find("web-app-1.0.0-rc-1.tgz").orElseThrow().name()).isEqualTo("web-app");
      assertThat(index.find("own-1.0.0.tgz")).isEmpty();
    }

    try (var second = this.index(taken, "web:1.0.0")) {
      assertThat(second.find("web-1.0.0.tgz")).isEmpty();
    }
  }

  @Test
  @DisplayName("a stored line that is not a chart is refused")
  void damagedLine() {
    assertThatThrownBy(() -> HelmUpstreamChart.parse("web\t1.0.0"))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("not a chart");
  }
}
