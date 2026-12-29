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
package io.repsy.protocols.pypi.shared.proxy;

import io.repsy.libs.proxy.upstream.DigestCheckingInputStream;
import io.repsy.libs.proxy.upstream.LimitedInputStream;
import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.libs.proxy.upstream.UpstreamFile;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.libs.proxy.upstream.UpstreamUrlUtils;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import tools.jackson.databind.ObjectMapper;

/** Reads projects from the upstream package indexes of a proxy repository. */
public class PypiUpstreamClient {

  private static final String SIMPLE = "/simple";
  private static final Map<String, String> INDEX_HEADERS =
      Map.of(
          "Accept",
          "application/vnd.pypi.simple.v1+json, application/vnd.pypi.simple.v1+html;q=0.2,"
              + " text/html;q=0.1",
          "Accept-Encoding",
          "gzip");

  /** Far above every real index: that of {@code tf-nightly} has 1.5 MB (December 2026). */
  private static final long MAX_INDEX_SIZE = 32L * 1024 * 1024;

  private final UpstreamClient upstreamClient;
  private final PypiIndexReader indexReader;

  public PypiUpstreamClient(final UpstreamClient upstreamClient, final ObjectMapper objectMapper) {
    this.upstreamClient = upstreamClient;
    this.indexReader = new PypiIndexReader(objectMapper);
  }

  /**
   * The files of a project, of the first upstream that has it.
   *
   * @param upstreams The upstreams, first is asked first
   * @param packageName The normalized name
   * @return empty when no upstream has files of the project
   * @throws UpstreamUnavailableException when none had it and at least one could not be asked
   */
  public Optional<List<PypiIndexFile>> fetchIndex(
      final List<Upstream> upstreams, final String packageName)
      throws UpstreamUnavailableException {

    return UpstreamClient.firstAnswer(
        upstreams, packageName, upstream -> this.fetchIndex(upstream, packageName));
  }

  private Optional<List<PypiIndexFile>> fetchIndex(
      final Upstream upstream, final String packageName) throws IOException {

    for (final var uri : indexesOf(upstream, packageName)) {
      final var page = this.upstreamClient.fetch(upstream, uri, INDEX_HEADERS);

      if (page.isPresent()) {
        return this.read(page.get());
      }
    }

    return Optional.empty();
  }

  /**
   * The URL of an upstream is that of the registry ({@code https://pypi.org}) or of its index
   * ({@code https://pypi.org/simple}). An index below another path ({@code
   * https://download.pytorch.org/whl/cpu}) is found, too.
   */
  private static List<URI> indexesOf(final Upstream upstream, final String packageName)
      throws IOException {

    final var base = UpstreamUrlUtils.stripTrailingSlashes(upstream.url());
    final var project = "/" + packageName + "/";
    final var uris = new ArrayList<URI>();

    if (!base.endsWith(SIMPLE)) {
      uris.add(UpstreamUrlUtils.parse(base + SIMPLE + project));
    }

    if (StringUtils.hasText(UpstreamUrlUtils.parse(base).getPath())) {
      uris.add(UpstreamUrlUtils.parse(base + project));
    }

    return uris;
  }

  private Optional<List<PypiIndexFile>> read(final UpstreamFile page) throws IOException {

    try (var content = new LimitedInputStream(page.content(), MAX_INDEX_SIZE)) {
      return Optional.of(this.indexReader.read(content, page.uri()))
          .filter(files -> !files.isEmpty());
    }
  }

  /** The file of that name, or the metadata file of the one it belongs to. */
  public static Optional<PypiIndexFile> findFile(
      final List<PypiIndexFile> index, final String filename) {

    return index.stream()
        .flatMap(file -> Stream.concat(Stream.of(file), file.metadataFile().stream()))
        .filter(file -> file.filename().equals(filename))
        .findFirst();
  }

  /**
   * A file of an index, streamed and checked against its hash on the way.
   *
   * @param upstreams The upstreams the index may come from
   * @return empty when there is no such file
   * @throws UpstreamUnavailableException when the upstream could not be asked
   */
  public Optional<PypiUpstreamFile> fetchFile(
      final List<Upstream> upstreams, final PypiIndexFile file)
      throws UpstreamUnavailableException {

    if (upstreams.isEmpty()) {
      return Optional.empty();
    }

    try {
      final var uri = UpstreamUrlUtils.parse(file.url());

      return this.upstreamClient
          .fetch(UpstreamUrlUtils.ownerOf(upstreams, uri), uri, Map.of())
          .map(found -> check(found, file.digest()));
    } catch (final IOException e) {
      throw new UpstreamUnavailableException("The file could not be fetched", e);
    }
  }

  private static PypiUpstreamFile check(final UpstreamFile file, final @Nullable String digest) {

    return digest == null
        ? new PypiUpstreamFile(file.content(), file.length(), false)
        : new PypiUpstreamFile(
            new DigestCheckingInputStream(file.content(), digest, file.length()),
            file.length(),
            true);
  }
}
