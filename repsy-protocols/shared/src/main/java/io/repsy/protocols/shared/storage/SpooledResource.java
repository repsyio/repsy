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

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.AbstractResource;

/**
 * A file read whole from a stream before it is answered, so its length is known and a source that
 * breaks off half-way is an error instead of a short file (RPS-2977). It waits in an {@link
 * EncryptedTempFile} that is unlinked at once: nothing is left on disk when it is never read. It
 * can be read once. Whoever reads the stream closes it; whoever does not read it, as for a {@code
 * HEAD}, closes the resource.
 */
public final class SpooledResource extends AbstractResource implements Closeable {

  private final InputStream content;
  private final long length;
  private final String filename;
  private final AtomicBoolean opened = new AtomicBoolean();

  private SpooledResource(final EncryptedTempFile file, final String filename) throws IOException {
    this.length = file.size();
    this.filename = filename;
    this.content = file.openInputStream();
  }

  /** Reads {@code source} to its end. The caller closes it. */
  public static SpooledResource of(final InputStream source, final String filename)
      throws IOException {

    try (var file = EncryptedTempFile.create(null, "repsy-proxy-")) {
      try (var out = file.openOutputStream()) {
        source.transferTo(out);
      }

      return new SpooledResource(file, filename);
    }
  }

  @Override
  public InputStream getInputStream() {

    if (!this.opened.compareAndSet(false, true)) {
      throw new IllegalStateException("The spooled file can be read once");
    }

    return this.content;
  }

  @Override
  public void close() throws IOException {
    this.content.close();
  }

  @Override
  public boolean exists() {
    return true;
  }

  @Override
  public boolean isOpen() {
    return true;
  }

  @Override
  public long contentLength() {
    return this.length;
  }

  @Override
  public String getFilename() {
    return this.filename;
  }

  @Override
  public String getDescription() {
    return "spooled " + this.filename;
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
