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

import java.util.Optional;

/**
 * A version of a package, addressed like in the flat container of a feed.
 *
 * @param packageId The id in lower case
 * @param version The normalized version in lower case
 */
public record NuGetPackageFile(String packageId, String version) {

  private static final String NUPKG = ".nupkg";
  private static final String NUSPEC = ".nuspec";

  /** The id, the version and the file name. */
  private static final int PATH_PARTS = 3;

  /** Empty when the id or the version is not a valid one. */
  public static Optional<NuGetPackageFile> of(final String packageId, final String version) {

    return NuGetUpstreamNames.normalizeId(packageId)
        .flatMap(
            id ->
                NuGetUpstreamNames.normalizeVersion(version)
                    .map(normalized -> new NuGetPackageFile(id, normalized)));
  }

  /**
   * The version a path below the package base address names.
   *
   * @param path {@code <id>/<version>/<id>.<version>.nupkg} or {@code <id>/<version>/<id>.nuspec}
   * @return empty when the file has another name, such as a symbol package, or is not a valid one
   */
  public static Optional<NuGetPackageFile> parse(final String path) {

    final var parts = path.split("/", -1);

    if (parts.length != PATH_PARTS) {
      return Optional.empty();
    }

    final var name = parts[2];
    final var isFile =
        name.equalsIgnoreCase(parts[0] + "." + parts[1] + NUPKG)
            || name.equalsIgnoreCase(parts[0] + NUSPEC);

    return isFile ? of(parts[0], parts[1]) : Optional.empty();
  }

  /** The path of the package below the package base address. */
  public String nupkgPath() {
    return this.directory() + this.packageId + "." + this.version + NUPKG;
  }

  /** The path of the manifest below the package base address. */
  public String nuspecPath() {
    return this.directory() + this.packageId + NUSPEC;
  }

  private String directory() {
    return this.packageId + "/" + this.version + "/";
  }
}
