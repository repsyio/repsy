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

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;

/**
 * Copies a stream to an {@link EncryptedTempFile} while it is read, and hands the file over once
 * the end was reached (RPS-2991). A client gets a file of an upstream at once this way, and it can
 * still be cached. A stream that fails or is closed early leaves nothing behind, and a copy that
 * fails does not disturb the reader.
 */
@Slf4j
public final class SpoolingInputStream extends FilterInputStream {

  private static final int SKIP_BUFFER_SIZE = 8192;

  private final EncryptedTempFile file;
  private final OutputStream out;
  private final Consumer<EncryptedTempFile> onComplete;
  private boolean copying = true;

  /**
   * @param content The stream to read
   * @param onComplete Takes over the complete file and has to close it
   */
  public SpoolingInputStream(
      final InputStream content, final Consumer<EncryptedTempFile> onComplete) throws IOException {

    super(content);
    this.file = EncryptedTempFile.create(null, "repsy-proxy-");

    try {
      this.out = this.file.openOutputStream();
    } catch (final IOException e) {
      this.file.close();
      throw e;
    }

    this.onComplete = onComplete;
  }

  @Override
  public int read() throws IOException {

    final var single = new byte[1];

    return this.read(single, 0, 1) == -1 ? -1 : Byte.toUnsignedInt(single[0]);
  }

  @Override
  public int read(final byte[] buffer, final int offset, final int length) throws IOException {

    final var count = super.read(buffer, offset, length);

    if (count == -1) {
      this.complete();
    } else {
      this.copy(buffer, offset, count);
    }

    return count;
  }

  /** Skipped bytes are read, or the file would miss them. */
  @Override
  public long skip(final long count) throws IOException {

    final var buffer = new byte[SKIP_BUFFER_SIZE];
    long skipped = 0;

    while (skipped < count) {
      final var read = this.read(buffer, 0, (int) Math.min(buffer.length, count - skipped));

      if (read == -1) {
        break;
      }

      skipped += read;
    }

    return skipped;
  }

  @Override
  public boolean markSupported() {
    return false;
  }

  @Override
  public void close() throws IOException {

    if (this.copying) {
      this.abandon();
    }

    super.close();
  }

  private void copy(final byte[] buffer, final int offset, final int count) {

    if (!this.copying) {
      return;
    }

    try {
      this.out.write(buffer, offset, count);
    } catch (final IOException e) {
      log.warn("A file of an upstream is not cached, its copy failed: {}", e.getMessage());
      this.abandon();
    }
  }

  private void complete() {

    if (!this.copying) {
      return;
    }

    try {
      this.out.close();
    } catch (final IOException e) {
      log.warn("A file of an upstream is not cached, its copy failed: {}", e.getMessage());
      this.abandon();
      return;
    }

    this.copying = false;
    this.onComplete.accept(this.file);
  }

  private void abandon() {

    this.copying = false;

    try (this.file) {
      this.out.close();
    } catch (final IOException e) {
      log.debug("The unfinished copy could not be closed: {}", e.getMessage());
    }
  }
}
