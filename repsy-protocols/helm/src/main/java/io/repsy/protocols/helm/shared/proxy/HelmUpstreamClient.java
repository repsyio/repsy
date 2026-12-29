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

import io.repsy.libs.proxy.upstream.DigestCheckingInputStream;
import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.libs.proxy.upstream.UpstreamFile;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.libs.proxy.upstream.UpstreamUrlUtils;
import io.repsy.protocols.helm.shared.constants.HelmConstants;
import io.repsy.protocols.shared.storage.EncryptedTempFile;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.GZIPOutputStream;
import lombok.RequiredArgsConstructor;

/** Reads classic Helm repositories, the upstreams of a proxy repository. */
@RequiredArgsConstructor
public class HelmUpstreamClient {

  /** The index of Bitnami, the largest known one, has 27 MB. */
  private static final long MAX_INDEX_SIZE = 100L * 1024 * 1024;

  private static final Map<String, String> INDEX_HEADERS = Map.of("Accept-Encoding", "gzip");

  private final UpstreamClient upstreamClient;

  /**
   * The index of an upstream, to be read with {@link HelmUpstreamIndex}. An upstream without one is
   * not a Helm repository or refuses the credentials: it cannot answer, and is not one without
   * charts.
   *
   * @return A file to be closed by the caller
   * @throws UpstreamUnavailableException when there is no index that can be read to its end
   */
  public EncryptedTempFile fetchIndex(final Upstream upstream) throws UpstreamUnavailableException {

    final var base = UpstreamUrlUtils.stripTrailingSlashes(upstream.url()) + "/";

    try {
      final var uri = UpstreamUrlUtils.parse(base + HelmConstants.INDEX_YAML);
      final var index =
          this.upstreamClient
              .fetch(upstream, uri, INDEX_HEADERS)
              .orElseThrow(() -> new IOException("The upstream has no " + uri));

      return store(index, base);
    } catch (final IOException e) {
      throw new UpstreamUnavailableException("The index of an upstream could not be read", e);
    }
  }

  private static EncryptedTempFile store(final UpstreamFile index, final String base)
      throws IOException {

    try (var content =
        new BoundedIndexInputStream(index.content(), MAX_INDEX_SIZE, index.length())) {
      final var file = EncryptedTempFile.create(null, "repsy-proxy-");

      try (var out =
          new BufferedWriter(
              new OutputStreamWriter(
                  new GZIPOutputStream(file.openOutputStream()), StandardCharsets.UTF_8))) {
        HelmIndexReader.read(content, UpstreamUrlUtils.parse(base), out);
      } catch (final IOException | RuntimeException e) {
        file.close();
        throw e;
      }

      return file;
    }
  }

  /**
   * The archive of a chart, streamed and checked against its digest on the way. One without a
   * digest is not checked and must not be cached.
   *
   * @param upstream The upstream whose index has the chart; its credentials are sent to its own
   *     origin only
   * @return The archive, whose content is to be closed by the caller; empty when it is not there
   * @throws UpstreamUnavailableException when the upstream could not be asked
   */
  public Optional<UpstreamFile> fetchChart(final Upstream upstream, final HelmUpstreamChart chart)
      throws UpstreamUnavailableException {

    final var url = chart.url();

    if (url == null) {
      return Optional.empty();
    }

    try {
      final var uri = UpstreamUrlUtils.parse(url);

      return this.upstreamClient
          .fetch(UpstreamUrlUtils.ownerOf(List.of(upstream), uri), uri, Map.of())
          .map(file -> check(file, chart));
    } catch (final IOException e) {
      throw new UpstreamUnavailableException("The chart could not be fetched", e);
    }
  }

  private static UpstreamFile check(final UpstreamFile file, final HelmUpstreamChart chart) {

    final var digest = chart.digest();

    return digest == null
        ? file
        : new UpstreamFile(
            new DigestCheckingInputStream(file.content(), digest, file.length()),
            file.length(),
            file.uri());
  }
}
