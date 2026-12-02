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
package io.repsy.os.server.protocols.shared.retention.dtos;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One version a retention policy may delete.
 *
 * @param packageName the name {@code packageRegex} is matched against (Maven {@code
 *     group:artifact}, npm {@code @scope/name})
 * @param groupKey the versions that share it compete for the {@code keepLastN} places; the package
 *     name, or for a Maven SNAPSHOT build the SNAPSHOT version it belongs to
 * @param version the name {@code keepVersionRegex} is matched against and the run history shows
 * @param createdAt when the version was published
 * @param prerelease whether {@code prereleaseOnly} may delete it
 * @param pinned whether the format forbids deleting it (an npm dist-tag points to it)
 * @param size the bytes of the version, null when the format does not record them
 */
public record RetentionVersion(
    String packageName,
    String groupKey,
    String version,
    Instant createdAt,
    boolean prerelease,
    boolean pinned,
    @Nullable Long size) {

  /** A version whose package is its own group. */
  public static RetentionVersion of(
      final String packageName,
      final String version,
      final Instant createdAt,
      final boolean prerelease,
      final boolean pinned,
      final @Nullable Long size) {

    return new RetentionVersion(
        packageName, packageName, version, createdAt, prerelease, pinned, size);
  }
}
