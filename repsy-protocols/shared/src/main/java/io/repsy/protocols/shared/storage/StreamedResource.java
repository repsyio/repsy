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
package io.repsy.protocols.shared.storage;

import java.io.InputStream;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.InputStreamResource;

/** A stream that is answered while it arrives, with the length its source announced (RPS-2991). */
public final class StreamedResource extends InputStreamResource {

  private final long length;

  private StreamedResource(final InputStream content, final long length) {
    super(content);
    this.length = length;
  }

  /** A negative length means that it is not known; the answer is then sent in chunks. */
  public static InputStreamResource of(final InputStream content, final long length) {
    return length < 0 ? new InputStreamResource(content) : new StreamedResource(content, length);
  }

  @Override
  public long contentLength() {
    return this.length;
  }

  @Override
  public boolean equals(final @Nullable Object other) {
    return this == other;
  }

  @Override
  public int hashCode() {
    return System.identityHashCode(this);
  }
}
