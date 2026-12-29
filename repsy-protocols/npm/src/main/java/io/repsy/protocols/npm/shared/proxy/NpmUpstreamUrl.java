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

import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.protocols.npm.shared.utils.NpmTarballUrlUtils;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Objects;
import lombok.experimental.UtilityClass;

/** The addresses of an upstream registry. */
@UtilityClass
class NpmUpstreamUrl {

  private static final int HTTPS_PORT = 443;
  private static final int HTTP_PORT = 80;
  private static final int OTHER_ORIGIN = -1;

  /** The packument, the scope escaped the way every client does. */
  static URI packument(final Upstream upstream, final String fullName) throws IOException {
    return parse(
        NpmTarballUrlUtils.stripTrailingSlashes(upstream.url())
            + "/"
            + fullName.replace("/", "%2F"));
  }

  static URI parse(final String url) throws IOException {

    try {
      return new URI(url);
    } catch (final URISyntaxException e) {
      throw new IOException("The upstream URL is not usable", e);
    }
  }

  /**
   * The upstream a tarball belongs to: the one with its origin, and of several the one that shares
   * the longest path with it. A tarball of another origin (a content network) is fetched without
   * credentials and with the certificate check on.
   *
   * @param upstreams The upstreams, not empty
   */
  static Upstream ownerOf(final List<Upstream> upstreams, final URI tarball) throws IOException {

    var owner =
        new Upstream(tarball.toString(), false, upstreams.getFirst().connectTimeout(), null);
    var longest = OTHER_ORIGIN;

    for (final var upstream : upstreams) {
      final var shared = sharedPath(parse(upstream.url()), tarball);

      if (shared > longest) {
        owner = upstream;
        longest = shared;
      }
    }

    return owner;
  }

  private static int sharedPath(final URI upstream, final URI tarball) {

    if (!isSameOrigin(upstream, tarball)) {
      return OTHER_ORIGIN;
    }

    final var path = NpmTarballUrlUtils.stripTrailingSlashes(pathOf(upstream)) + "/";

    return pathOf(tarball).startsWith(path) ? path.length() : 0;
  }

  private static String pathOf(final URI uri) {
    return Objects.requireNonNullElse(uri.getRawPath(), "");
  }

  private static boolean isSameOrigin(final URI one, final URI other) {

    final var host = one.getHost();
    final var scheme = one.getScheme();

    return host != null
        && scheme != null
        && host.equalsIgnoreCase(other.getHost())
        && scheme.equalsIgnoreCase(other.getScheme())
        && portOf(one) == portOf(other);
  }

  private static int portOf(final URI uri) {

    if (uri.getPort() != -1) {
      return uri.getPort();
    }

    return "https".equalsIgnoreCase(uri.getScheme()) ? HTTPS_PORT : HTTP_PORT;
  }
}
