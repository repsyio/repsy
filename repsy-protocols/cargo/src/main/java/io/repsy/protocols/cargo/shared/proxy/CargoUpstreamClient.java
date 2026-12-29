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

import io.repsy.libs.proxy.upstream.DigestCheckingInputStream;
import io.repsy.libs.proxy.upstream.LimitedInputStream;
import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.libs.proxy.upstream.UpstreamFile;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.libs.proxy.upstream.UpstreamUrlUtils;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Reads crates from the upstream Cargo registries (sparse index) of a proxy repository. */
@RequiredArgsConstructor
public class CargoUpstreamClient {

  private static final Map<String, String> INDEX_HEADERS = Map.of("Accept-Encoding", "gzip");
  private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");
  private static final Pattern TEMPLATE = Pattern.compile("\\S+");

  /** Far above every real index: that of {@code windows-sys} has 0.5 MB (December 2026). */
  private static final long MAX_INDEX_SIZE = 16L * 1024 * 1024;

  private final UpstreamClient upstreamClient;
  private final ObjectMapper objectMapper;

  /**
   * The index of a crate, of the first upstream that has it.
   *
   * @param upstreams The upstreams, first is asked first
   * @param crateName The name in lower case, as cargo asks for it
   * @return empty when no upstream has the crate
   * @throws UpstreamUnavailableException when none had it and at least one could not be asked
   */
  public Optional<CargoUpstreamIndex> fetchIndex(
      final List<Upstream> upstreams, final String crateName) throws UpstreamUnavailableException {

    return UpstreamClient.firstAnswer(
        upstreams, crateName, upstream -> this.fetchIndex(upstream, crateName));
  }

  private Optional<CargoUpstreamIndex> fetchIndex(final Upstream upstream, final String crateName)
      throws IOException {

    final var content =
        this.fetchText(upstream, CargoDownloadUrlUtils.indexPathOf(crateName))
            .filter(text -> !text.isBlank());

    if (content.isEmpty()) {
      return Optional.empty();
    }

    if (!content.get().startsWith("{")) {
      throw new IOException("The upstream did not answer with the index of a crate");
    }

    return Optional.of(new CargoUpstreamIndex(this.fetchDownloadTemplate(upstream), content.get()));
  }

  private String fetchDownloadTemplate(final Upstream upstream) throws IOException {

    return this.fetchText(upstream, "config.json")
        .flatMap(this::readJson)
        .map(config -> config.path("dl").asString(""))
        .filter(template -> TEMPLATE.matcher(template).matches())
        .orElseThrow(() -> new IOException("The upstream has no config.json with a dl"));
  }

  private Optional<String> fetchText(final Upstream upstream, final String path)
      throws IOException {

    final var base = UpstreamUrlUtils.stripTrailingSlashes(upstream.url());
    final var file =
        this.upstreamClient.fetch(
            upstream, UpstreamUrlUtils.parse(base + "/" + path), INDEX_HEADERS);

    if (file.isEmpty()) {
      return Optional.empty();
    }

    try (var content = new LimitedInputStream(file.get().content(), MAX_INDEX_SIZE)) {
      return Optional.of(new String(content.readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  /** A version of an index; a line that cannot be read is passed over, as cargo does. */
  public Optional<CargoUpstreamCrate> findCrate(
      final CargoUpstreamIndex index, final String version) {

    return index
        .content()
        .lines()
        .filter(line -> line.contains(version))
        .flatMap(line -> this.readJson(line).stream())
        .filter(entry -> version.equals(entry.path("vers").asString("")))
        .findFirst()
        .map(entry -> crateOf(index.downloadTemplate(), entry, version));
  }

  private Optional<JsonNode> readJson(final String json) {

    try {
      return Optional.of(this.objectMapper.readTree(json));
    } catch (final JacksonException _) {
      return Optional.empty();
    }
  }

  private static CargoUpstreamCrate crateOf(
      final String template, final JsonNode entry, final String version) {

    final var checksum = entry.path("cksum").asString("");

    return new CargoUpstreamCrate(
        CargoDownloadUrlUtils.expand(template, entry.path("name").asString(""), version, checksum),
        SHA256.matcher(checksum).matches() ? "sha256:" + checksum : null);
  }

  /**
   * The {@code .crate} of a version, streamed and checked against its checksum on the way.
   *
   * @param upstreams The upstreams the index may come from
   * @return empty when there is no such file
   * @throws UpstreamUnavailableException when the upstream could not be asked
   */
  public Optional<CargoUpstreamFile> fetchCrate(
      final List<Upstream> upstreams, final CargoUpstreamCrate crate)
      throws UpstreamUnavailableException {

    if (upstreams.isEmpty()) {
      return Optional.empty();
    }

    try {
      final var uri = UpstreamUrlUtils.parse(crate.url());

      return this.upstreamClient
          .fetch(UpstreamUrlUtils.ownerOf(upstreams, uri), uri, Map.of())
          .map(file -> check(file, crate.digest()));
    } catch (final IOException e) {
      throw new UpstreamUnavailableException("The crate could not be fetched", e);
    }
  }

  private static CargoUpstreamFile check(final UpstreamFile file, final @Nullable String digest) {

    return digest == null
        ? new CargoUpstreamFile(file.content(), file.length(), false)
        : new CargoUpstreamFile(
            new DigestCheckingInputStream(file.content(), digest, file.length()),
            file.length(),
            true);
  }
}
