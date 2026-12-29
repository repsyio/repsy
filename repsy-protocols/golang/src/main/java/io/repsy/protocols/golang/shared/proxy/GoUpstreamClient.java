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
package io.repsy.protocols.golang.shared.proxy;

import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.libs.proxy.upstream.UpstreamFile;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.libs.proxy.upstream.UpstreamZipInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;

/** Reads modules from the upstream module proxies of a proxy repository (RPS-2994). */
@RequiredArgsConstructor
public class GoUpstreamClient {

  /** The largest {@code go.mod} the go command accepts; the other text files are smaller. */
  private static final int MAX_TEXT_SIZE = 16 * 1024 * 1024;

  private final UpstreamClient upstreamClient;

  /**
   * The version list, or the {@code .info} or {@code .mod} of a version, read to its end.
   *
   * @param upstreams The upstreams, first is asked first
   * @return empty when no upstream has it
   * @throws UpstreamUnavailableException when none had it and at least one could not be asked
   */
  public Optional<byte[]> fetchText(final List<Upstream> upstreams, final GoProxyPath path)
      throws UpstreamUnavailableException {

    return UpstreamClient.firstAnswer(
        upstreams,
        path.path(),
        upstream -> {
          final var file = this.fetch(upstream, path);

          return file.isEmpty() ? Optional.empty() : Optional.of(readText(file.get()));
        });
  }

  /**
   * The zip of a version, to be closed by the caller.
   *
   * @param upstreams The upstreams, first is asked first
   * @return empty when no upstream has it
   * @throws UpstreamUnavailableException when none had it and at least one could not be asked
   */
  public Optional<UpstreamZipInputStream> fetchZip(
      final List<Upstream> upstreams, final GoProxyPath path) throws UpstreamUnavailableException {

    return UpstreamClient.firstAnswer(
        upstreams,
        path.path(),
        upstream -> {
          final var file = this.fetch(upstream, path);

          return file.isEmpty()
              ? Optional.empty()
              : Optional.of(UpstreamZipInputStream.open(file.get().content(), file.get().length()));
        });
  }

  private Optional<UpstreamFile> fetch(final Upstream upstream, final GoProxyPath path)
      throws IOException {

    return this.upstreamClient.fetch(upstream, uriOf(upstream, path), Map.of());
  }

  private static URI uriOf(final Upstream upstream, final GoProxyPath path) throws IOException {

    try {
      return UpstreamClient.uriOf(upstream.url(), path.path());
    } catch (final IllegalArgumentException e) {
      throw new IOException("The upstream URL is not usable", e);
    }
  }

  /** None of the text files starts with a {@code <}, but the login page of an upstream does. */
  private static byte[] readText(final UpstreamFile file) throws IOException {

    try (var content = file.content()) {
      final var text = content.readNBytes(MAX_TEXT_SIZE + 1);

      if (text.length > MAX_TEXT_SIZE || (text.length > 0 && text[0] == '<')) {
        throw new IOException("The upstream did not answer with a file of a module");
      }

      if (file.length() >= 0 && text.length != file.length()) {
        throw new IOException("The upstream broke off");
      }

      return text;
    }
  }
}
