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
package io.repsy.protocols.nuget.shared.proxy;

import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.libs.proxy.upstream.UpstreamUrlUtils;
import java.io.IOException;
import java.net.URI;
import org.jspecify.annotations.Nullable;

/**
 * What the service index of an upstream names, often on other hosts than its own.
 *
 * @param packageBaseAddress The flat container, {@code null} when the feed has none
 * @param registrationsBaseUrl The registrations, {@code null} when the feed has none
 */
public record NuGetUpstreamResources(
    @Nullable String packageBaseAddress, @Nullable String registrationsBaseUrl) {

  URI versions(final String packageId) throws IOException {
    return below(this.packageBaseAddress, packageId + "/index.json");
  }

  URI file(final String path) throws IOException {
    return below(this.packageBaseAddress, path);
  }

  URI registrationIndex(final String packageId) throws IOException {
    return below(this.registrationsBaseUrl, packageId + "/index.json");
  }

  URI registrationLeaf(final NuGetPackageFile file) throws IOException {
    return below(this.registrationsBaseUrl, file.packageId() + "/" + file.version() + ".json");
  }

  /** A feed without the resource cannot say whether it has the package. */
  private static URI below(final @Nullable String base, final String path) throws IOException {

    if (base == null) {
      throw new IOException("The service index of the upstream lacks a resource");
    }

    return UpstreamClient.uriOf(UpstreamUrlUtils.parse(base).toString(), path);
  }
}
