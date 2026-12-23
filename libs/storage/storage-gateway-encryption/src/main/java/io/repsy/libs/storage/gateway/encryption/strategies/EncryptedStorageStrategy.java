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
package io.repsy.libs.storage.gateway.encryption.strategies;

import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.libs.storage.core.dtos.StaleFile;
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.dtos.TrashCleanupResult;
import io.repsy.libs.storage.core.exceptions.InvalidStoragePathException;
import io.repsy.libs.storage.core.exceptions.IsADirectoryException;
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.libs.storage.gateway.encryption.contracts.RepoKeyProvider;
import io.repsy.libs.storage.gateway.encryption.exceptions.EncryptedObjectException;
import io.repsy.libs.storage.gateway.encryption.format.EncryptionAlgorithm;
import io.repsy.libs.storage.gateway.encryption.format.ObjectHeader;
import io.repsy.libs.storage.gateway.encryption.streams.DecryptedResource;
import io.repsy.libs.storage.gateway.encryption.streams.EncryptingInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;

/**
 * Encrypts the content of every object of another {@link StorageStrategy} (RPS-2950, epic
 * RPS-2948). The wrapped strategy (the file system, S3) stores only ciphertext: an {@code
 * ObjectHeader} that names the algorithm and the repository key, then Tink's streaming AEAD
 * ciphertext ({@link EncryptionAlgorithm#AES256_GCM_HKDF_1MB}). Each repository has its own data
 * key ({@link RepoKeyProvider}); every object gets a content key derived from it.
 *
 * <p>What callers see is the plaintext: {@link #get} answers a {@link DecryptedResource} whose
 * length is the plaintext length and whose stream seeks by segment, and every size (usages,
 * listings, stale files) counts plaintext bytes. The ciphertext length is a fixed function of the
 * plaintext length, so no size is stored anywhere.
 *
 * <p>An append re-encrypts the object: the old plaintext and the new bytes are streamed through the
 * encryption into a {@link StorageStrategy#write} of the wrapped strategy, which replaces the
 * object only once the whole stream was read. A failed append therefore leaves the object as it
 * was, as the contract asks.
 *
 * <p>The key of a write is the one of the repository the path belongs to: its storage key, or for a
 * direct path (the SBOM files, {@code sbom/<repoId>/...}) the first segment that is a UUID. A path
 * that names no repository cannot be written.
 *
 * <p>Every path goes through {@link #storedPath} before it reaches the wrapped strategy (RPS-2967):
 * each segment below the repository is encrypted with AES-256-SIV under a path key derived from the
 * repository key ({@link io.repsy.libs.storage.gateway.encryption.format.PathSegmentCipher}), so
 * the storage holds no package name, version or file name. The listings answer the names in
 * plaintext and leave out a name that does not decrypt (one stored without the encryption). The
 * repository segment stays as it is, so the trash, a rename and a transfer of a repository work on
 * the stored paths unchanged.
 *
 * <p>A name too long for its encrypted form is stored under a hashed name of fixed length, and its
 * encrypted name in a name record beside it: a small object of its own, written before the first
 * object below the name and deleted with it. A record of its own rather than a field of the object
 * header, because a directory has no header, and a listing that finds a hashed name reads one
 * record instead of the header of every object below it.
 */
public class EncryptedStorageStrategy implements StorageStrategy {

  /** A name record holds the ciphertext of one name; anything longer is not one. */
  private static final int MAX_NAME_RECORD_SIZE = 4096;

  private static final Pattern UUID_SEGMENT =
      Pattern.compile(
          "\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}");

  private final StorageStrategy delegate;
  private final RepoKeyProvider keys;
  private final EncryptionAlgorithm algorithm;
  private final StoredPathMapper pathMapper;

  public EncryptedStorageStrategy(final StorageStrategy delegate, final RepoKeyProvider keys) {
    this.delegate = delegate;
    this.keys = keys;
    this.algorithm = EncryptionAlgorithm.AES256_GCM_HKDF_1MB;
    this.pathMapper = new StoredPathMapper(keys, path -> readNameRecord(delegate, path));
  }

  /** The wrapped strategy, which holds the ciphertext. */
  public StorageStrategy delegate() {
    return this.delegate;
  }

  @Override
  public void createDirectory(final String name) {
    final var path = StoragePath.ofPath(name);
    final var stored = this.storedPath(path);

    this.writeNameRecords("", path);
    this.delegate.createDirectory(stored.getPath());
  }

  /** Deletes the object or directory, and the name record of its name if it has one. */
  @Override
  public void delete(final StoragePath storagePath) {
    this.delegate.delete(this.storedPath(storagePath));
    this.pathMapper.nameRecordPathOf(storagePath).ifPresent(this.delegate::delete);
  }

  /**
   * Empties the trash of the wrapped strategy. The bytes it reports freed are stored bytes, the
   * ciphertext: the trash is not part of any usage, so nothing converts them.
   */
  @Override
  public CompletableFuture<TrashCleanupResult> clearTrash() {
    return this.delegate.clearTrash();
  }

  @Override
  public long calculatePathUsage(final StoragePath paths) {
    final var path = this.storedPath(paths);

    try {
      return this.delegate.get(path, "").map(EncryptedStorageStrategy::plaintextLength).orElse(0L);
    } catch (final IsADirectoryException _) {
      return this.delegate.listStorageItems(asDirectory(path)).stream()
          .filter(item -> !item.isDirectory() && item.getSize() != null)
          .filter(item -> !StoredPathMapper.isNameRecord(item.getName()))
          .mapToLong(item -> EncryptionAlgorithm.plaintextSize(item.getSize()))
          .sum();
    }
  }

  @Override
  public long getFileUsage(final StoragePath storagePath, final String repoName) {
    return this.plaintextLength(storagePath, repoName);
  }

  /**
   * Renames the object; the content and its header stay as they are. The usage of a dropped
   * duplicate is answered in plaintext bytes.
   */
  @Override
  public BaseUsages renameObject(final StoragePath storagePath, final String digest) {
    checkDigest(digest);

    final var source = this.storedPath(storagePath);
    final var target = this.pathMapper.toStoredSiblingName(storagePath, digest);

    this.pathMapper
        .siblingNameRecord(storagePath, digest)
        .ifPresent(nameRecord -> this.writeNameRecord("", nameRecord));
    final var usages = this.delegate.renameObject(source, target);
    this.pathMapper.nameRecordPathOf(storagePath).ifPresent(this.delegate::delete);
    final long stored = usages.getDiskUsage();

    return BaseUsages.ofDisk(stored < 0 ? -EncryptionAlgorithm.plaintextSize(-stored) : stored);
  }

  @Override
  public BaseUsages write(
      final String repoName, final StoragePath storagePath, final InputStream inputStream) {
    final long existing = this.plaintextLength(storagePath, repoName);
    final long written = this.encryptInto(repoName, storagePath, inputStream);

    return BaseUsages.ofDisk(written - existing);
  }

  @Override
  public BaseUsages append(final String repoName, final StoragePath path, final byte[] data) {
    return this.appendStream(repoName, path, new ByteArrayInputStream(data));
  }

  @Override
  public BaseUsages appendStream(
      final String repoName, final StoragePath storagePath, final InputStream inputStream) {
    final Optional<Resource> existing = this.delegate.get(this.storedPath(storagePath), repoName);

    if (existing.isEmpty()) {
      return BaseUsages.ofDisk(this.encryptInto(repoName, storagePath, inputStream));
    }

    final long before = plaintextLength(existing.get());
    final InputStream content;

    try {
      content =
          new SequenceInputStream(
              new DecryptedResource(existing.get(), this.keys, null).getInputStream(), inputStream);
    } catch (final IOException e) {
      closeQuietly(inputStream, e);
      throw new UncheckedIOException("The object to append to cannot be read", e);
    }

    return BaseUsages.ofDisk(this.encryptInto(repoName, storagePath, content) - before);
  }

  /** Encrypts {@code plaintext} into the object and answers the plaintext bytes it held. */
  private long encryptInto(
      final String repoName, final StoragePath storagePath, final InputStream plaintext) {
    final EncryptingInputStream encrypted;

    try {
      encrypted =
          new EncryptingInputStream(
              plaintext, this.keys.getCurrentKey(repoIdOf(storagePath)), this.algorithm);
    } catch (final IOException | RuntimeException e) {
      closeQuietly(plaintext, e);
      throw e instanceof final IOException io
          ? new UncheckedIOException("The content cannot be encrypted", io)
          : (RuntimeException) e;
    }

    try (encrypted) {
      final var stored = this.storedPath(storagePath);
      this.writeNameRecords(repoName, storagePath);
      this.delegate.write(repoName, stored, encrypted);
      return encrypted.plaintextBytes();
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Writes the name records of the hashed names of {@code path} that are not stored yet, before
   * anything is stored below them: a listing then never finds a hashed name without its record.
   */
  private void writeNameRecords(final String repoName, final StoragePath path) {
    for (final var nameRecord : this.pathMapper.nameRecordsOf(path)) {
      this.writeNameRecord(repoName, nameRecord);
    }
  }

  private void writeNameRecord(
      final String repoName, final StoredPathMapper.NameRecord nameRecord) {
    if (this.delegate.get(nameRecord.path(), repoName).isEmpty()) {
      this.delegate.write(
          repoName, nameRecord.path(), new ByteArrayInputStream(nameRecord.content()));
    }
  }

  private static Optional<byte[]> readNameRecord(
      final StorageStrategy delegate, final StoragePath path) {
    final Optional<Resource> stored;

    try {
      stored = delegate.get(path, "");
    } catch (final IsADirectoryException _) {
      return Optional.empty();
    }

    if (stored.isEmpty()) {
      return Optional.empty();
    }

    try (var in = stored.get().getInputStream()) {
      return Optional.of(in.readNBytes(MAX_NAME_RECORD_SIZE));
    } catch (final IOException e) {
      throw new UncheckedIOException("The name record " + path.getPath() + " cannot be read", e);
    }
  }

  @Override
  public List<StaleFile> listStaleFiles(
      final StoragePath directory, final Instant notModifiedSince) {
    return this.pathMapper
        .staleFilesInDirectory(
            directory, this.delegate.listStaleFiles(this.storedPath(directory), notModifiedSince))
        .stream()
        .map(file -> new StaleFile(file.name(), EncryptionAlgorithm.plaintextSize(file.size())))
        .collect(Collectors.toCollection(ArrayList::new));
  }

  @Override
  public Optional<Resource> get(final StoragePath path, final String repoName) {
    return this.delegate
        .get(this.storedPath(path), repoName)
        .map(stored -> new DecryptedResource(stored, this.keys, fileNameOf(path)));
  }

  /**
   * The listings answer a list the caller may change, as the wrapped strategies do: the Maven
   * directory page adds its up link to it.
   */
  @Override
  public List<StorageItemInfo> listDirectoryContents(final StoragePath storagePath) {
    return this.pathMapper
        .namesInDirectory(
            storagePath, this.delegate.listDirectoryContents(this.storedPath(storagePath)))
        .stream()
        .map(EncryptedStorageStrategy::withPlaintextSize)
        .collect(Collectors.toCollection(ArrayList::new));
  }

  @Override
  public List<StorageItemInfo> listStorageItems(final StoragePath storagePath) {
    return this.pathMapper
        .itemsInTree(storagePath, this.delegate.listStorageItems(this.storedPath(storagePath)))
        .stream()
        .map(EncryptedStorageStrategy::withPlaintextSize)
        .collect(Collectors.toCollection(ArrayList::new));
  }

  @Override
  public BaseUsages getUsages(
      final StoragePath storagePath, final String repoName, final long contentLength) {
    return BaseUsages.ofDisk(contentLength - this.plaintextLength(storagePath, repoName));
  }

  /**
   * The header of one stored object of the repository, read from the wrapped strategy without
   * decrypting anything (RPS-2951, the diagnostics of the key page): the first file found going
   * down the directory listings of the repository, in at most {@code maxListings} listings.
   *
   * @return empty when no object was found within the listings
   * @throws EncryptedObjectException when the object found has no valid header
   */
  public Optional<ObjectHeader> findSampleHeader(final UUID repoId, final int maxListings)
      throws EncryptedObjectException {
    final var directories = new ArrayDeque<String>();
    directories.add("");

    for (int listings = 0; !directories.isEmpty() && listings < maxListings; listings++) {
      final var header = this.findHeaderIn(repoId, directories.poll(), directories);

      if (header.isPresent()) {
        return Optional.of(ObjectHeader.parse(header.get()));
      }
    }

    return Optional.empty();
  }

  /**
   * The header bytes of the first object in {@code directory} that has one; the subdirectories it
   * lists are added to {@code directories}.
   */
  private Optional<byte[]> findHeaderIn(
      final UUID repoId, final String directory, final ArrayDeque<String> directories) {
    for (final var item : this.listDirectoryContents(StoragePath.of(repoId, directory))) {
      final var header = this.visit(repoId, directory, item, directories);

      if (header.isPresent()) {
        return header;
      }
    }

    return Optional.empty();
  }

  /** The header of {@code item} if it is an object that has one; a directory is queued instead. */
  private Optional<byte[]> visit(
      final UUID repoId,
      final String directory,
      final StorageItemInfo item,
      final ArrayDeque<String> directories) {
    final var name = stripSlash(item.getName());

    if (isNavigationEntry(name)) {
      return Optional.empty();
    }

    if (item.isDirectory()) {
      directories.add(directory + name + "/");
      return Optional.empty();
    }

    return this.readHeader(StoragePath.of(repoId, directory + name));
  }

  private static boolean isNavigationEntry(final String name) {
    return name.isEmpty() || "..".equals(name);
  }

  private Optional<byte[]> readHeader(final StoragePath path) {
    final var stored = this.delegate.get(this.storedPath(path), "");

    if (stored.isEmpty()) {
      return Optional.empty();
    }

    try (var in = stored.get().getInputStream()) {
      return Optional.of(in.readNBytes(ObjectHeader.LENGTH));
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String stripSlash(final String name) {
    return name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
  }

  /**
   * The path the wrapped strategy stores the object at {@code path} at: its segments below the
   * repository encrypted (RPS-2967).
   *
   * @throws InvalidStoragePathException when a segment is {@code .} or {@code ..}, or the encrypted
   *     path would be too long for the storage
   */
  public StoragePath storedPath(final StoragePath path) {
    return this.pathMapper.toStored(path);
  }

  /**
   * Refuses a digest that leaves the directory. The stored name is base64url, so the wrapped
   * strategy can no longer refuse it: it is refused here, before it is encrypted.
   */
  private static void checkDigest(final String digest) {
    if (digest.isEmpty()
        || digest.equals(".")
        || digest.contains("..")
        || digest.contains("/")
        || digest.contains("\\")) {
      throw new InvalidStoragePathException("invalidStoragePath");
    }
  }

  private static @Nullable String fileNameOf(final StoragePath path) {
    final String fileName = path.getRelativePath().getFileName();

    return fileName.isEmpty() ? null : fileName;
  }

  private long plaintextLength(final StoragePath storagePath, final String repoName) {
    return this.delegate
        .get(this.storedPath(storagePath), repoName)
        .map(EncryptedStorageStrategy::plaintextLength)
        .orElse(0L);
  }

  private static long plaintextLength(final Resource stored) {
    try {
      return EncryptionAlgorithm.plaintextSize(stored.contentLength());
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static StorageItemInfo withPlaintextSize(final StorageItemInfo item) {
    final Long size = item.getSize();

    if (item.isDirectory() || size == null) {
      return item;
    }

    return StorageItemInfo.builder()
        .name(item.getName())
        .createdAt(item.getCreatedAt())
        .size(EncryptionAlgorithm.plaintextSize(size))
        .directory(false)
        .path(item.getPath())
        .build();
  }

  /** {@code path} as a directory, so a prefix listing does not take in its siblings. */
  private static StoragePath asDirectory(final StoragePath path) {
    if (path.getPath().endsWith("/")) {
      return path;
    }

    final UUID storageKey = path.getStorageKey();

    return storageKey == null
        ? StoragePath.ofPath(path.getPath() + "/")
        : StoragePath.of(storageKey, path.getRelativePath().getPath() + "/");
  }

  /** The repository whose key encrypts the object at {@code path}. */
  static UUID repoIdOf(final StoragePath path) {
    final UUID storageKey = path.getStorageKey();

    if (storageKey != null) {
      return storageKey;
    }

    for (final var segment : path.getPath().split("/", -1)) {
      if (UUID_SEGMENT.matcher(segment).matches()) {
        return UUID.fromString(segment);
      }
    }

    throw new IllegalArgumentException(
        "The storage path " + path.getPath() + " names no repository to encrypt it for");
  }

  private static void closeQuietly(final InputStream in, final Exception cause) {
    try {
      in.close();
    } catch (final IOException e) {
      cause.addSuppressed(e);
    }
  }
}
