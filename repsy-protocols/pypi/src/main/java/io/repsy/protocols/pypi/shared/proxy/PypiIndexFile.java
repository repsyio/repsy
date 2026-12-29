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

import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * A file the index of a project lists.
 *
 * @param url The address at the upstream
 * @param digest The algorithm, a colon and the hash in hex
 * @param requiresPython The Python versions it is for (PEP 503)
 * @param yanked The reason it was yanked for, empty without one; null when it is not yanked
 * @param metadata The digest of its separate metadata file (PEP 658), empty when that has none;
 *     null when there is no such file
 * @param size The size in bytes; an HTML index does not have it
 */
public record PypiIndexFile(
    String filename,
    String url,
    @Nullable String digest,
    @Nullable String requiresPython,
    @Nullable String yanked,
    @Nullable String metadata,
    @Nullable Long size) {

  private static final String METADATA_SUFFIX = ".metadata";

  /** The metadata file, which the index names only as an attribute of this one. */
  Optional<PypiIndexFile> metadataFile() {

    if (this.metadata == null) {
      return Optional.empty();
    }

    return Optional.of(
        new PypiIndexFile(
            this.filename + METADATA_SUFFIX,
            this.url + METADATA_SUFFIX,
            this.metadata.isEmpty() ? null : this.metadata,
            null,
            null,
            null,
            null));
  }
}
