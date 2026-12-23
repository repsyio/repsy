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
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.security.GeneralSecurityException;
import java.util.Arrays;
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

  /**
   * The plaintext as a stream. When the storage reads the object as a seekable channel (a file, or
   * an object store that serves ranges, RPS-2957), the decryption reads through it, so a skip
   * fetches only the segments that the following reads need. Otherwise the stored stream is read
   * from the start and a skip reads through the bytes before the range.
   */
  @Override
  public InputStream getInputStream() throws IOException {
    final var readable = this.stored.readableChannel();

    if (readable instanceof final SeekableByteChannel seekable) {
      return this.decrypt(seekable);
    }

    return this.decrypt(Channels.newInputStream(readable));
  }

  private InputStream decrypt(final SeekableByteChannel seekable) throws IOException {
    try {
      final var headerBytes = readHeader(seekable);

      return this.decrypt(headerBytes, new OffsetChannel(seekable, ObjectHeader.LENGTH));
    } catch (final IOException | RuntimeException e) {
      seekable.close();
      throw e;
    }
  }

  private InputStream decrypt(final InputStream in) throws IOException {
    try {
      final long storedSize = this.stored.contentLength();
      final var headerBytes = in.readNBytes(ObjectHeader.LENGTH);
      final var channel = new ResourceChannel(this.stored, ObjectHeader.LENGTH, storedSize, in);

      return this.decrypt(headerBytes, channel);
    } catch (final IOException | RuntimeException e) {
      in.close();
      throw e;
    }
  }

  private InputStream decrypt(final byte[] headerBytes, final SeekableByteChannel ciphertext)
      throws IOException {

    final var header = ObjectHeader.parse(headerBytes);
    final var algorithm = EncryptionAlgorithm.of(header.algorithmId());
    final var key = this.key(header);

    try {
      return new SeekableChannelInputStream(
          algorithm.streamingAead(key.key()).newSeekableDecryptingChannel(ciphertext, headerBytes));
    } catch (final GeneralSecurityException e) {
      throw new EncryptedObjectException("The object cannot be decrypted", e);
    }
  }

  /**
   * The {@link ObjectHeader} bytes at the start of the channel, fewer when the object is shorter.
   */
  private static byte[] readHeader(final SeekableByteChannel channel) throws IOException {
    final var header = ByteBuffer.allocate(ObjectHeader.LENGTH);
    channel.position(0);

    int n = 0;

    while (header.hasRemaining() && n >= 0) {
      n = channel.read(header);
    }

    return Arrays.copyOf(header.array(), header.position());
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
