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
package io.repsy.os.server.security.scan.sbom.dtos;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * An SBOM file found with pushed versions (RPS-2816).
 *
 * @param versions the versions it belongs to
 * @param bytes the file: the document, or an in-toto statement or DSSE envelope around it
 * @param origin where it was found, for the log
 */
public record PublishedSbomCandidate(List<String> versions, byte[] bytes, String origin) {

  @Override
  public boolean equals(final @Nullable Object other) {
    return other
            instanceof
            PublishedSbomCandidate(
                final var thatVersions,
                final var thatBytes,
                final var thatOrigin)
        && this.versions.equals(thatVersions)
        && Arrays.equals(this.bytes, thatBytes)
        && this.origin.equals(thatOrigin);
  }

  @Override
  public int hashCode() {
    return Objects.hash(this.versions, Arrays.hashCode(this.bytes), this.origin);
  }

  @Override
  public String toString() {
    return "PublishedSbomCandidate[versions=%s, bytes=%d bytes, origin=%s]"
        .formatted(this.versions, this.bytes.length, this.origin);
  }
}
