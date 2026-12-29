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
package io.repsy.protocols.docker.shared.proxy;

import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import java.util.Set;
import org.springframework.util.StringUtils;

/**
 * Where an image lives in an upstream registry (RPS-2991). The path of the upstream URL is the
 * namespace of its images: with {@code https://ghcr.io/astral-sh} the image {@code uv} is {@code
 * ghcr.io/astral-sh/uv}. Docker Hub without a path means its official images.
 *
 * @param origin Scheme, host and port
 * @param name The name of the image in the upstream
 */
record DockerUpstreamUrl(String origin, String name) {

  private static final String DOCKER_HUB = "https://registry-1.docker.io";
  private static final String OFFICIAL_IMAGES = "library";
  private static final Set<String> DOCKER_HUB_HOSTS =
      Set.of("registry-1.docker.io", "docker.io", "index.docker.io");

  static DockerUpstreamUrl of(final String upstreamUrl, final String imageName) throws IOException {

    final var uri = parse(upstreamUrl);
    final var path = uri.getPath();

    if (uri.getHost() == null || path == null) {
      throw new IOException("The upstream URL has no host");
    }

    final var isDockerHub = DOCKER_HUB_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT));
    final var namespace =
        StringUtils.trimLeadingCharacter(StringUtils.trimTrailingCharacter(path, '/'), '/');
    final var origin = isDockerHub ? DOCKER_HUB : uri.getScheme() + "://" + uri.getAuthority();

    if (namespace.isEmpty()) {
      return new DockerUpstreamUrl(
          origin, isDockerHub ? OFFICIAL_IMAGES + "/" + imageName : imageName);
    }

    return new DockerUpstreamUrl(origin, namespace + "/" + imageName);
  }

  private static URI parse(final String upstreamUrl) throws IOException {

    try {
      return URI.create(upstreamUrl);
    } catch (final IllegalArgumentException e) {
      throw new IOException("The upstream URL is not usable", e);
    }
  }

  URI manifest(final String reference) {
    return URI.create(this.origin + "/v2/" + this.name + "/manifests/" + reference);
  }

  URI blob(final String digest) {
    return URI.create(this.origin + "/v2/" + this.name + "/blobs/" + digest);
  }

  String pullScope() {
    return "repository:" + this.name + ":pull";
  }
}
