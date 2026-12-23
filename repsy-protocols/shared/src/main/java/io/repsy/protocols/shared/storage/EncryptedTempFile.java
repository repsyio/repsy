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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;

/**
 * A temporary file whose bytes are encrypted on disk with a random key that only this object holds
 * (RPS-2953): an upload kept outside the storage is never written to the disk in plaintext, and a
 * file left behind by a crash cannot be read, because its key went with the process.
 *
 * <p>The cipher is AES-256 in CTR mode with a random initial counter for every write, so the file
 * has the size of its plaintext and can be read from any offset. CTR does not authenticate: the
 * file only lives while the request that made it runs, in a directory of the process, and whoever
 * can change it there can change the process too. The aim is that the disk never holds the
 * plaintext.
 *
 * <p>Write the file once with {@link #openOutputStream()}, read it as often as needed with {@link
 * #openInputStream()}, and {@link #close()} it to delete it.
 */
@Slf4j
public final class EncryptedTempFile implements Closeable {

  private static final String TRANSFORMATION = "AES/CTR/NoPadding";
  private static final String ALGORITHM = "AES";
  private static final int KEY_BYTES = 32;
  private static final int BLOCK_BYTES = 16;
  private static final int BUFFER_SIZE = 64 * 1024;
  private static final BigInteger COUNTER_MODULUS = BigInteger.ONE.shiftLeft(BLOCK_BYTES * 8);
  private static final SecureRandom RANDOM = new SecureRandom();

  private final Path file;
  private final SecretKeySpec key;

  /** The initial counter of the bytes written last; a new random one for every write. */
  private final AtomicReference<byte[]> initialCounter = new AtomicReference<>(new byte[0]);

  private EncryptedTempFile(final Path file) {
    this.file = file;
    this.key = new SecretKeySpec(randomBytes(KEY_BYTES), ALGORITHM);
  }

  /**
   * Creates an empty file, readable by its owner only, in {@code directory}, or in the default
   * temporary-file directory when it is {@code null}.
   */
  public static EncryptedTempFile create(@Nullable final Path directory, final String prefix)
      throws IOException {
    final var file =
        directory == null
            ? Files.createTempFile(prefix, ".tmp", ownerOnly())
            : Files.createTempFile(directory, prefix, ".tmp", ownerOnly());

    return new EncryptedTempFile(file);
  }

  /** The file on disk. Its bytes are ciphertext: read them with {@link #openInputStream()}. */
  public Path path() {
    return this.file;
  }

  /** The number of bytes written, which is the size of the file. */
  public long size() throws IOException {
    return Files.size(this.file);
  }

  /**
   * Opens the file for writing from its start; what is written is encrypted on the way, under a new
   * random initial counter.
   */
  public OutputStream openOutputStream() throws IOException {
    final Cipher cipher;

    try {
      final var iv = new byte[BLOCK_BYTES];
      RANDOM.nextBytes(iv);
      cipher = Cipher.getInstance(TRANSFORMATION);
      cipher.init(Cipher.ENCRYPT_MODE, this.key, new IvParameterSpec(iv));
      this.initialCounter.set(iv);
    } catch (final GeneralSecurityException e) {
      throw unsupported(e);
    }

    final var out = Files.newOutputStream(this.file, StandardOpenOption.TRUNCATE_EXISTING);
    return new BufferedOutputStream(new CipherOutputStream(out, cipher), BUFFER_SIZE);
  }

  /** Opens the plaintext from the start. The caller closes the stream. */
  public InputStream openInputStream() throws IOException {
    return this.openInputStream(0);
  }

  /** Opens the plaintext from {@code offset}. The caller closes the stream. */
  public InputStream openInputStream(final long offset) throws IOException {
    final var cipher = this.decryptingCipherAt(offset);
    final InputStream in = Files.newInputStream(this.file);

    try {
      // The stream of a file skips by moving its position: nothing is read.
      in.skipNBytes(offset);
      return new BufferedInputStream(new CipherInputStream(in, cipher), BUFFER_SIZE);
    } catch (final IOException | RuntimeException e) {
      in.close();
      throw e;
    }
  }

  /** Deletes the file. The key is forgotten with this object. */
  @Override
  public void close() {
    try {
      Files.deleteIfExists(this.file);
    } catch (final IOException e) {
      log.warn("Could not delete the temporary file {}", this.file, e);
    }
  }

  /** A decrypting cipher positioned at byte {@code offset} of the key stream. */
  private Cipher decryptingCipherAt(final long offset) {
    try {
      final var cipher = Cipher.getInstance(TRANSFORMATION);
      cipher.init(
          Cipher.DECRYPT_MODE, this.key, new IvParameterSpec(this.counterAt(offset / BLOCK_BYTES)));
      final int intoBlock = (int) (offset % BLOCK_BYTES);

      if (intoBlock > 0) {
        cipher.update(new byte[intoBlock]);
      }
      return cipher;
    } catch (final GeneralSecurityException e) {
      throw unsupported(e);
    }
  }

  private static IllegalStateException unsupported(final GeneralSecurityException e) {
    return new IllegalStateException("Every Java runtime has to support " + TRANSFORMATION, e);
  }

  /** The counter block of block {@code index}: the initial counter plus the index, mod 2^128. */
  private byte[] counterAt(final long index) {
    final var counter =
        new BigInteger(1, this.initialCounter.get())
            .add(BigInteger.valueOf(index))
            .mod(COUNTER_MODULUS);
    final var bytes = counter.toByteArray();
    final var block = new byte[BLOCK_BYTES];
    final int length = Math.min(bytes.length, BLOCK_BYTES);

    System.arraycopy(bytes, bytes.length - length, block, BLOCK_BYTES - length, length);
    return block;
  }

  private static byte[] randomBytes(final int count) {
    final var bytes = new byte[count];
    RANDOM.nextBytes(bytes);
    return bytes;
  }

  /**
   * Owner-only permissions (SonarCloud S5443): the default temporary directory is shared, so the
   * file must not be readable by other users. On a file system without POSIX attributes the default
   * attributes apply.
   */
  private static FileAttribute<?>[] ownerOnly() {
    return FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
        ? new FileAttribute<?>[] {
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        }
        : new FileAttribute<?>[0];
  }
}
