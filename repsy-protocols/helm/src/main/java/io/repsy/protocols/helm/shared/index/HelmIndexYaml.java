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
package io.repsy.protocols.helm.shared.index;

import io.repsy.protocols.helm.shared.index.dtos.HelmIndexEntryInfo;
import io.repsy.protocols.helm.shared.index.dtos.HelmIndexInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

/** Writes {@code index.yaml}. The charts come last, so that more of them can follow. */
@UtilityClass
public class HelmIndexYaml {

  private static final String ENTRIES = "entries";
  private static final String NO_ENTRIES = ENTRIES + ": {}\n";

  /** The whole index. */
  public static String write(final HelmIndexInfo index) {

    final var options = new DumperOptions();
    options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
    options.setPrettyFlow(false);

    final Map<String, List<Map<String, Object>>> entries = new LinkedHashMap<>();
    index
        .getEntries()
        .forEach(
            (name, charts) ->
                entries.put(
                    name,
                    new ArrayList<>(charts.stream().map(HelmIndexYaml::entryToMap).toList())));

    final Map<String, Object> root = new LinkedHashMap<>();
    root.put("apiVersion", index.getApiVersion());
    root.put("generated", index.getGenerated());
    root.put(ENTRIES, entries);

    return new Yaml(options).dump(root);
  }

  /** The index up to its last chart: a {@link #key} and its {@link #item}s have to follow. */
  public static String writeOpen(final HelmIndexInfo index) {

    final var yaml = write(index);

    return yaml.endsWith(NO_ENTRIES)
        ? yaml.substring(0, yaml.length() - NO_ENTRIES.length()) + ENTRIES + ":\n"
        : yaml;
  }

  /**
   * The line that starts another chart.
   *
   * @param name A name without characters YAML has to escape; quoted, as it may be {@code null}
   */
  public static String key(final String name) {
    return "  \"" + name + "\":\n";
  }

  /** The line of a chart version, whose entry is one line of YAML. */
  public static String item(final String entry) {
    return "  - " + entry + "\n";
  }

  private static Map<String, Object> entryToMap(final HelmIndexEntryInfo entry) {

    final Map<String, Object> map = new LinkedHashMap<>();
    map.put("name", entry.getName());
    map.put("version", entry.getVersion());
    putIfPresent(map, "description", entry.getDescription());
    putIfPresent(map, "appVersion", entry.getAppVersion());
    putIfPresent(map, "type", entry.getType());
    putIfPresent(map, "apiVersion", entry.getApiVersion());
    putIfPresent(map, "dependencies", entry.getDependencies());
    map.put("digest", entry.getDigest());
    map.put("urls", entry.getUrls());
    map.put("created", entry.getCreated());

    return map;
  }

  private static void putIfPresent(
      final Map<String, Object> map, final String key, final @Nullable Object value) {
    if (value != null) {
      map.put(key, value);
    }
  }
}
