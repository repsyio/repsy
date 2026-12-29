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
package io.repsy.protocols.npm.shared.proxy;

import io.repsy.libs.proxy.upstream.DigestCheckingInputStream;
import io.repsy.libs.proxy.upstream.LimitedInputStream;
import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.libs.proxy.upstream.UpstreamFile;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.libs.proxy.upstream.UpstreamUrlUtils;
import io.repsy.protocols.npm.shared.constants.NpmConstants;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Reads packages from the upstream npm registries of a proxy repository. */
@RequiredArgsConstructor
public class NpmUpstreamClient {

  private static final TypeReference<Map<String, Object>> PACKUMENT = new TypeReference<>() {};
  private static final String FULL = "application/json";
  private static final String ABBREVIATED =
      "application/vnd.npm.install-v1+json; q=1.0, application/json; q=0.8";

  /** The document of {@code renovate}, one of the largest, has 79 MB (December 2026). */
  private static final long MAX_PACKUMENT_SIZE = 128L * 1024 * 1024;

  private final UpstreamClient upstreamClient;
  private final ObjectMapper objectMapper;

  /**
   * The packument of the first upstream that has the package, as the upstream wrote it.
   *
   * @param upstreams The upstreams, first is asked first
   * @param fullName The name with its scope
   * @param abbreviated Whether the install document is enough; an upstream without one answers the
   *     full packument
   * @return empty when no upstream has the package
   * @throws UpstreamUnavailableException when none had it and at least one could not be asked
   */
  public Optional<Map<String, Object>> fetchPackument(
      final List<Upstream> upstreams, final String fullName, final boolean abbreviated)
      throws UpstreamUnavailableException {

    final var headers =
        Map.of("Accept", abbreviated ? ABBREVIATED : FULL, "Accept-Encoding", "gzip");

    return UpstreamClient.firstAnswer(
        upstreams,
        fullName,
        upstream -> {
          final var file =
              this.upstreamClient.fetch(
                  upstream, NpmUpstreamUrl.packument(upstream, fullName), headers);

          return file.isEmpty() ? Optional.empty() : this.read(file.get());
        });
  }

  /** A document without versions is that of a package that was unpublished. */
  private Optional<Map<String, Object>> read(final UpstreamFile file) throws IOException {

    try (var content = new LimitedInputStream(file.content(), MAX_PACKUMENT_SIZE)) {
      return Optional.of(this.objectMapper.readValue(content, PACKUMENT))
          .filter(packument -> packument.get(NpmConstants.VERSIONS) instanceof Map);
    } catch (final JacksonException e) {
      throw new IOException("The upstream did not answer with a packument", e);
    }
  }

  /**
   * The tarball of a version, streamed and checked against its checksum on the way.
   *
   * @param upstreams The upstreams the packument may come from
   * @param dist The {@code dist} of the version in the packument
   * @return empty when there is no such file
   * @throws UpstreamUnavailableException when the upstream could not be asked
   */
  public Optional<NpmUpstreamTarball> fetchTarball(
      final List<Upstream> upstreams, final Map<?, ?> dist) throws UpstreamUnavailableException {

    if (upstreams.isEmpty() || !(dist.get(NpmConstants.TARBALL) instanceof final String url)) {
      return Optional.empty();
    }

    try {
      final var uri = UpstreamUrlUtils.parse(url);

      return this.upstreamClient
          .fetch(UpstreamUrlUtils.ownerOf(upstreams, uri), uri, Map.of())
          .map(file -> check(file, dist));
    } catch (final IOException e) {
      throw new UpstreamUnavailableException("The tarball could not be fetched", e);
    }
  }

  private static NpmUpstreamTarball check(final UpstreamFile file, final Map<?, ?> dist) {

    return NpmIntegrityUtils.digestOf(dist)
        .map(
            digest ->
                new NpmUpstreamTarball(
                    new DigestCheckingInputStream(file.content(), digest, file.length()),
                    file.length(),
                    true))
        .orElseGet(() -> new NpmUpstreamTarball(file.content(), file.length(), false));
  }
}
