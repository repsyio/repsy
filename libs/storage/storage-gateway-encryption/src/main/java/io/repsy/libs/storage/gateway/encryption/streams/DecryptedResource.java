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
package io.repsy.libs.storage.gateway.encryption.streams;

import io.repsy.libs.storage.gateway.encryption.contracts.RepoKeyProvider;
import io.repsy.libs.storage.gateway.encryption.dtos.RepoKey;
import io.repsy.libs.storage.gateway.encryption.exceptions.EncryptedObjectException;
import io.repsy.libs.storage.gateway.encryption.format.EncryptionAlgorithm;
import io.repsy.libs.storage.gateway.encryption.format.ObjectHeader;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.util.NoSuchElementException;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;

/**
 * The plaintext of a stored, encrypted object. Its length is the plaintext length, computed from
 * the stored length without reading the object. Its stream reads the header, fetches the key it
 * names and decrypts with a seekable channel, so {@link InputStream#skip} moves to the segment it
 * needs instead of decrypting the ones before it. A stored object that is not encrypted, names an
 * unknown key, or was changed or truncated fails the read with an {@link EncryptedObjectException}.
 *
 * <p>It is not a file ({@link #isFile()} is false and {@link #getFile()} throws), so no caller can
 * read the stored bytes past the decryption.
 */
public final class DecryptedResource extends AbstractResource {

  private final Resource stored;
  private final RepoKeyProvider keys;
  private final @Nullable String filename;

  /**
   * The plaintext of {@code stored}. {@code filename} is the plaintext name of the object: the
   * stored one is encrypted (RPS-2967).
   */
  public DecryptedResource(
      final Resource stored, final RepoKeyProvider keys, final @Nullable String filename) {
    this.stored = stored;
    this.keys = keys;
    this.filename = filename;
  }

  @Override
  public boolean exists() {
    return this.stored.exists();
  }

  @Override
  public boolean isReadable() {
    return this.stored.isReadable();
  }

  @Override
  public long contentLength() throws IOException {
    return EncryptionAlgorithm.plaintextSize(this.stored.contentLength());
  }

  @Override
  public long lastModified() throws IOException {
    return this.stored.lastModified();
  }

  @Override
  public @Nullable String getFilename() {
    return this.filename;
  }

  @Override
  public String getDescription() {
    return "Encrypted " + this.stored.getDescription();
  }

  @Override
  public InputStream getInputStream() throws IOException {
    final long storedSize = this.stored.contentLength();
    final var in = this.stored.getInputStream();

    try {
      final var headerBytes = in.readNBytes(ObjectHeader.LENGTH);
      final var header = ObjectHeader.parse(headerBytes);
      final var algorithm = EncryptionAlgorithm.of(header.algorithmId());
      final var key = this.key(header);
      final var channel = new ResourceChannel(this.stored, ObjectHeader.LENGTH, storedSize, in);

      return new SeekableChannelInputStream(
          algorithm.streamingAead(key.key()).newSeekableDecryptingChannel(channel, headerBytes));
    } catch (final IOException | RuntimeException e) {
      in.close();
      throw e;
    } catch (final GeneralSecurityException e) {
      in.close();
      throw new EncryptedObjectException("The object cannot be decrypted", e);
    }
  }

  private RepoKey key(final ObjectHeader header) throws EncryptedObjectException {
    try {
      return this.keys.getKey(header.keyId());
    } catch (final NoSuchElementException e) {
      throw new EncryptedObjectException("The key " + header.keyId() + " does not exist", e);
    }
  }

  @Override
  public boolean equals(final @Nullable Object other) {
    return this == other
        || other instanceof final DecryptedResource that && this.stored.equals(that.stored);
  }

  @Override
  public int hashCode() {
    return this.stored.hashCode();
  }
}
