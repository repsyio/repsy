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

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.libs.storage.core.dtos.StaleFile;
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.dtos.TrashCleanupResult;
import io.repsy.libs.storage.core.exceptions.InvalidStoragePathException;
import io.repsy.libs.storage.core.exceptions.IsADirectoryException;
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.libs.storage.gateway.encryption.contracts.RepoKeyProvider;
import io.repsy.libs.storage.gateway.encryption.dtos.RepoKey;
import io.repsy.libs.storage.gateway.encryption.dtos.TrashEntry;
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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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
 *
 * <p>A rekey (RPS-2952) gives a repository a new key, so its objects get new names. While it runs,
 * {@link RepoKeyProvider#findPreviousPathKey} names the old key and every object is looked for
 * under both names: a read finds it under either, a listing shows each name once, a delete deletes
 * both, and a write stores the object under its new name and deletes the old one. {@link
 * #moveToCurrentNames} moves the objects left under the old names, their content encrypted again
 * with the new key. A write and the move of the same object hold the lock of the object, and a
 * delete holds the repository ({@link RekeyLocks}), so a move never brings back old content.
 */
public class EncryptedStorageStrategy implements StorageStrategy {

  /** The trash retention of Repsy OS ({@code TRASH_RETENTION}) unless a strategy is given one. */
  public static final Duration DEFAULT_TRASH_RETENTION = Duration.ofDays(7);

  private static final String INVALID_STORAGE_PATH = "invalidStoragePath";

  /** A name record holds the ciphertext of one name; anything longer is not one. */
  private static final int MAX_NAME_RECORD_SIZE = 4096;

  private static final Pattern UUID_SEGMENT =
      Pattern.compile(
          "\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}");

  private final StorageStrategy delegate;
  private final RepoKeyProvider keys;
  private final EncryptionAlgorithm algorithm;
  private final StoredPathMapper pathMapper;

  /** The names made with the previous path key of a repository that is rekeyed (RPS-2952). */
  private final StoredPathMapper previousMapper;

  private final RekeyLocks rekeyLocks = new RekeyLocks();
  private final EncryptedTrash trash;

  /** A strategy whose trash keeps what a delete removed for {@link #DEFAULT_TRASH_RETENTION}. */
  public EncryptedStorageStrategy(final StorageStrategy delegate, final RepoKeyProvider keys) {
    this(delegate, keys, DEFAULT_TRASH_RETENTION);
  }

  /**
   * @param trashRetention how long the trash keeps what a delete removed (RPS-2979): the setting of
   *     the wrapped strategy's own trash
   */
  public EncryptedStorageStrategy(
      final StorageStrategy delegate, final RepoKeyProvider keys, final Duration trashRetention) {
    this.delegate = delegate;
    this.keys = keys;
    this.algorithm = EncryptionAlgorithm.AES256_GCM_HKDF_1MB;
    this.pathMapper = new StoredPathMapper(keys, path -> readNameRecord(delegate, path));
    this.previousMapper =
        new StoredPathMapper(new PreviousPathKeys(keys), path -> readNameRecord(delegate, path));
    this.trash =
        new EncryptedTrash(
            delegate, trashRetention, nameRecord -> this.writeNameRecord("", nameRecord));
  }

  /** The wrapped strategy, which holds the ciphertext. */
  public StorageStrategy delegate() {
    return this.delegate;
  }

  @Override
  public void createDirectory(final String name) {
    final var path = StoragePath.ofPath(name);
    checkLive(path);
    final var stored = this.storedPath(path);

    this.writeNameRecords("", path);
    this.delegate.createDirectory(stored.getPath());
  }

  /**
   * Moves the object or directory into a new entry of the trash of its repository (RPS-2979, see
   * {@link EncryptedTrash}); while the repository is rekeyed, under its previous name too. A whole
   * repository moves everything it holds but its trash. A wrapped strategy that cannot {@linkplain
   * StorageStrategy#move move} keeps the deleted objects in its own trash instead, with the name
   * record of the name if it has one.
   */
  @Override
  public void delete(final StoragePath storagePath) {
    checkLive(storagePath);

    try (var _ = this.lockRepo(storagePath)) {
      if (!this.trash.isEnabled() || StoredPathMapper.anchorOf(storagePath).isEmpty()) {
        this.deleteNamed(this.pathMapper, storagePath);
        this.deleteNamed(this.previousMappers(storagePath), storagePath);
        return;
      }

      final var now = Instant.now();

      if (StoredPathMapper.isAnchor(storagePath)) {
        this.trash.moveAnchorToTrash(this.mappersOf(storagePath), storagePath, now);
        return;
      }

      for (final var mapper : this.mappersOf(storagePath)) {
        this.trash.moveToTrash(mapper, storagePath, now);
      }
    }
  }

  private void deleteNamed(final StoredPathMapper mapper, final StoragePath path) {
    this.delegate.delete(mapper.toStored(path));
    mapper.nameRecordPathOf(path).ifPresent(this.delegate::delete);
  }

  private void deleteNamed(final List<StoredPathMapper> mappers, final StoragePath path) {
    mappers.forEach(mapper -> this.deleteNamed(mapper, path));
  }

  /**
   * Removes an object the caller replaced or moved, under the names of {@code mapper}: for good, or
   * into the wrapped strategy's trash when it cannot erase.
   */
  private void discardNamed(final StoredPathMapper mapper, final StoragePath path) {
    if (this.trash.isEnabled()) {
      this.trash.erase(mapper, path);
    } else {
      this.deleteNamed(mapper, path);
    }
  }

  /** Removes the object under its previous name, while its repository is rekeyed. */
  private void discardPreviousName(final StoragePath path) {
    this.previousMappers(path).forEach(mapper -> this.discardNamed(mapper, path));
  }

  /** Removes a stored object, a name record, for good when the wrapped strategy can. */
  private void discardStored(final StoragePath stored) {
    if (this.trash.isEnabled()) {
      this.delegate.erase(stored);
    } else {
      this.delegate.delete(stored);
    }
  }

  /**
   * Empties the trash: the entries of this strategy's trash whose retention is over, and the
   * expired part of the wrapped strategy's own trash, which still holds what was deleted before
   * RPS-2979 (or what a strategy that cannot move deletes). The bytes reported freed are stored
   * bytes, the ciphertext: the trash is not part of any usage, so nothing converts them.
   */
  @Override
  public CompletableFuture<TrashCleanupResult> clearTrash() {
    final var ownTrash = this.delegate.clearTrash();

    if (!this.trash.isEnabled()) {
      return ownTrash;
    }

    final var encrypted =
        CompletableFuture.supplyAsync(
            () -> this.trash.purgeExpired(Instant.now(), this.keys::hasKey, this::mappersOf),
            EncryptedStorageStrategy::startPurgeThread);

    return ownTrash.thenCombine(encrypted, TrashCleanupResult::plus);
  }

  /**
   * The entries of the trash of the repository of {@code path}, the oldest first (RPS-2979): what
   * {@link #restore} can bring back. While the repository is rekeyed, an entry the rekey is moving
   * is listed once.
   */
  public List<TrashEntry> listTrash(final StoragePath path) {
    final var anchor = this.requireAnchor(path);

    return this.mappersOf(anchor).stream()
        .flatMap(mapper -> this.trash.entries(mapper, anchor).stream())
        .distinct()
        .sorted(Comparator.comparing(TrashEntry::deletedAt))
        .toList();
  }

  /**
   * Moves what the entry {@code entryId} of the trash of the repository of {@code path} holds back
   * to where it was, replacing what is there now, and removes the entry.
   *
   * @return whether the trash had such an entry
   */
  public boolean restore(final StoragePath path, final String entryId) {
    final var anchor = this.requireAnchor(path);

    try (var _ = this.lockRepo(anchor)) {
      return this.mappersOf(anchor).stream()
          .anyMatch(mapper -> this.trash.restore(mapper, anchor, entryId));
    }
  }

  /**
   * Erases everything the wrapped strategy holds for the repository of {@code root}, its trash
   * included, for good (RPS-2979): the crypto-shredding of a deleted repository calls it before it
   * deletes the keys, which the trash needs to find its entries. Does nothing when the wrapped
   * strategy cannot erase; its own trash then expires what the repository's delete moved there.
   *
   * @param root the repository ({@code StoragePath.of(repoId, "")}) or a direct path of it ({@code
   *     sbom/<repoId>/})
   * @return what was erased
   */
  public TrashCleanupResult eraseRepository(final StoragePath root) {
    if (!this.trash.isEnabled()) {
      return TrashCleanupResult.EMPTY;
    }

    final var anchor = this.requireAnchor(root);

    try (var _ = this.lockRepo(anchor)) {
      return this.delegate.erase(anchor);
    }
  }

  private StoragePath requireAnchor(final StoragePath path) {
    if (!this.trash.isEnabled()) {
      throw new UnsupportedOperationException(
          "The wrapped storage keeps the trash, so it cannot be restored from here");
    }

    return StoredPathMapper.anchorOf(path)
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "The storage path " + path.getPath() + " names no repository"));
  }

  /** The purge of the trash runs on a thread of its own, as the wrapped strategies' do. */
  private static void startPurgeThread(final Runnable purge) {
    Thread.ofVirtual().name("encrypted-trash-purge").start(purge);
  }

  /** The mappers whose names the objects of the repository of {@code path} may have. */
  private List<StoredPathMapper> mappersOf(final StoragePath path) {
    return this.isRekeyed(path)
        ? List.of(this.pathMapper, this.previousMapper)
        : List.of(this.pathMapper);
  }

  /** The mapper of the previous names while the repository of {@code path} is rekeyed. */
  private List<StoredPathMapper> previousMappers(final StoragePath path) {
    return this.isRekeyed(path) ? List.of(this.previousMapper) : List.of();
  }

  /** Refuses a path in the trash: only the trash itself puts anything there. */
  private static void checkLive(final StoragePath path) {
    if (StoredPathMapper.isInTrash(path)) {
      throw new InvalidStoragePathException(INVALID_STORAGE_PATH);
    }
  }

  @Override
  public long calculatePathUsage(final StoragePath paths) {
    return this.mappersOf(paths).stream().mapToLong(mapper -> this.liveUsage(mapper, paths)).sum();
  }

  /** The usage below {@code path} under the names of {@code mapper}, without the trash. */
  private long liveUsage(final StoredPathMapper mapper, final StoragePath path) {
    final long usage = this.storedUsage(mapper.toStored(path));

    if (!StoredPathMapper.isAnchor(path)) {
      return usage;
    }

    final var trashed = mapper.toStored(StoredPathMapper.trashOf(path));

    return this.isListable(trashed) ? usage - this.treeUsage(trashed) : usage;
  }

  private long storedUsage(final StoragePath path) {
    try {
      return this.delegate.get(path, "").map(EncryptedStorageStrategy::plaintextLength).orElse(0L);
    } catch (final IsADirectoryException _) {
      return this.treeUsage(path);
    }
  }

  private long treeUsage(final StoragePath directory) {
    return this.delegate.listStorageItems(asDirectory(directory)).stream()
        .filter(item -> !item.isDirectory() && item.getSize() != null)
        .filter(item -> !StoredPathMapper.isNameRecord(item.getName()))
        .mapToLong(item -> EncryptionAlgorithm.plaintextSize(item.getSize()))
        .sum();
  }

  @Override
  public long getFileUsage(final StoragePath storagePath, final String repoName) {
    return this.plaintextLength(storagePath, repoName);
  }

  /**
   * Renames the object; the content and its header stay as they are. The usage of a dropped
   * duplicate is answered in plaintext bytes. An object a rekey has not moved yet is moved first.
   */
  @Override
  public BaseUsages renameObject(final StoragePath storagePath, final String digest) {
    checkDigest(digest);
    checkLive(storagePath);

    try (var _ = this.lockObject(storagePath)) {
      if (this.isRekeyed(storagePath)) {
        this.moveUnlocked("", storagePath);
      }

      return this.renameUnlocked(storagePath, digest);
    }
  }

  private BaseUsages renameUnlocked(final StoragePath storagePath, final String digest) {
    final var source = this.storedPath(storagePath);
    final var target = this.pathMapper.toStoredSiblingName(storagePath, digest);

    this.pathMapper
        .siblingNameRecord(storagePath, digest)
        .ifPresent(nameRecord -> this.writeNameRecord("", nameRecord));
    final var usages = this.delegate.renameObject(source, target);
    this.pathMapper.nameRecordPathOf(storagePath).ifPresent(this::discardStored);
    final long stored = usages.getDiskUsage();

    return BaseUsages.ofDisk(stored < 0 ? -EncryptionAlgorithm.plaintextSize(-stored) : stored);
  }

  @Override
  public BaseUsages write(
      final String repoName, final StoragePath storagePath, final InputStream inputStream) {
    checkLive(storagePath);

    try (var _ = this.lockObject(storagePath)) {
      final long existing = this.plaintextLength(storagePath, repoName);
      final long written = this.encryptInto(repoName, storagePath, inputStream);
      this.discardPreviousName(storagePath);

      return BaseUsages.ofDisk(written - existing);
    }
  }

  @Override
  public BaseUsages append(final String repoName, final StoragePath path, final byte[] data) {
    return this.appendStream(repoName, path, new ByteArrayInputStream(data));
  }

  @Override
  public BaseUsages appendStream(
      final String repoName, final StoragePath storagePath, final InputStream inputStream) {
    checkLive(storagePath);

    try (var _ = this.lockObject(storagePath)) {
      final var usages = this.appendUnlocked(repoName, storagePath, inputStream);
      this.discardPreviousName(storagePath);

      return usages;
    }
  }

  private BaseUsages appendUnlocked(
      final String repoName, final StoragePath storagePath, final InputStream inputStream) {
    final Optional<Resource> existing = this.findStored(storagePath, repoName);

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

  private void writeNameRecord(final String repoName, final StoredPathMapper.NameRecord record) {
    if (this.delegate.get(record.path(), repoName).isEmpty()) {
      this.delegate.write(repoName, record.path(), new ByteArrayInputStream(record.content()));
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
    final var current = this.staleFiles(this.pathMapper, directory, notModifiedSince);
    final List<StaleFile> previous =
        this.isRekeyed(directory)
            ? this.staleFiles(this.previousMapper, directory, notModifiedSince)
            : List.of();

    return distinctBy(current, previous, StaleFile::name).stream()
        .map(file -> new StaleFile(file.name(), EncryptionAlgorithm.plaintextSize(file.size())))
        .collect(Collectors.toCollection(ArrayList::new));
  }

  private List<StaleFile> staleFiles(
      final StoredPathMapper mapper, final StoragePath directory, final Instant notModifiedSince) {
    return mapper.staleFilesInDirectory(
        directory, this.delegate.listStaleFiles(mapper.toStored(directory), notModifiedSince));
  }

  @Override
  public Optional<Resource> get(final StoragePath path, final String repoName) {
    checkLive(path);

    return this.findStored(path, repoName)
        .map(stored -> new DecryptedResource(stored, this.keys, fileNameOf(path)));
  }

  /**
   * The stored object at {@code path}; while its repository is rekeyed, under its new name or else
   * its previous one. The new name is asked again last: a move writes the new name before it
   * deletes the previous one, so an object moved between the first two lookups is found.
   */
  private Optional<Resource> findStored(final StoragePath path, final String repoName) {
    final var stored = this.storedPath(path);

    if (!this.isRekeyed(path)) {
      return this.delegate.get(stored, repoName);
    }

    final var previous = this.previousMapper.toStored(path);

    return this.delegate
        .get(stored, repoName)
        .or(() -> this.delegate.get(previous, repoName))
        .or(() -> this.delegate.get(stored, repoName));
  }

  /**
   * The listings answer a list the caller may change, as the wrapped strategies do: the Maven
   * directory page adds its up link to it.
   */
  @Override
  public List<StorageItemInfo> listDirectoryContents(final StoragePath storagePath) {
    checkLive(storagePath);
    final boolean anchor = StoredPathMapper.isAnchor(storagePath);

    return this.namesInDirectory(storagePath).stream()
        .filter(item -> !anchor || !isTrashName(item.getName()))
        .map(EncryptedStorageStrategy::withPlaintextSize)
        .collect(Collectors.toCollection(ArrayList::new));
  }

  /**
   * The names in the directory; while its repository is rekeyed, those of both listings, each once.
   * The previous names are listed first: a move writes the new name before it deletes the previous
   * one, so an object moved in between is in the second listing.
   *
   * @throws ItemNotFoundException when the wrapped strategy has no such directory under either name
   */
  private List<StorageItemInfo> namesInDirectory(final StoragePath directory) {
    if (!this.isRekeyed(directory)) {
      return this.pathMapper.namesInDirectory(
          directory, this.delegate.listDirectoryContents(this.storedPath(directory)));
    }

    final var previous = this.findNamesInDirectory(this.previousMapper, directory);
    final var current = this.findNamesInDirectory(this.pathMapper, directory);

    if (previous.isEmpty() && current.isEmpty()) {
      throw new ItemNotFoundException("resourceNotFound");
    }

    return StoredPathMapper.sortListing(
        distinctBy(
            current.orElse(List.of()), previous.orElse(List.of()), StorageItemInfo::getName));
  }

  private Optional<List<StorageItemInfo>> findNamesInDirectory(
      final StoredPathMapper mapper, final StoragePath directory) {
    try {
      return Optional.of(
          mapper.namesInDirectory(
              directory, this.delegate.listDirectoryContents(mapper.toStored(directory))));
    } catch (final ItemNotFoundException _) {
      return Optional.empty();
    }
  }

  /**
   * The items of the tree; while its repository is rekeyed, those under both names, each once. A
   * directory that one of the names does not have is not listed under it.
   */
  @Override
  public List<StorageItemInfo> listStorageItems(final StoragePath storagePath) {
    checkLive(storagePath);
    final List<StorageItemInfo> items;

    if (this.isRekeyed(storagePath)) {
      final var previous = this.itemsInTree(this.previousMapper, storagePath, true);
      items = distinctBy(this.itemsInTree(this.pathMapper, storagePath, true), previous, treeKey());
    } else {
      items = this.itemsInTree(this.pathMapper, storagePath, false);
    }

    final var repoId = findRepoId(storagePath);

    return items.stream()
        .filter(
            item ->
                repoId.isEmpty() || !StoredPathMapper.isTrashItemPath(item.getPath(), repoId.get()))
        .map(EncryptedStorageStrategy::withPlaintextSize)
        .collect(Collectors.toCollection(ArrayList::new));
  }

  private static boolean isTrashName(final String name) {
    return StoredPathMapper.TRASH_NAME.equals(stripSlash(name));
  }

  private List<StorageItemInfo> itemsInTree(
      final StoredPathMapper mapper, final StoragePath root, final boolean onlyIfListable) {
    final var stored = mapper.toStored(root);

    if (onlyIfListable && !this.isListable(stored)) {
      return List.of();
    }

    return mapper.itemsInTree(root, this.delegate.listStorageItems(stored));
  }

  private boolean isListable(final StoragePath stored) {
    try {
      this.delegate.listDirectoryContents(stored);
      return true;
    } catch (final ItemNotFoundException _) {
      return false;
    }
  }

  private static Function<StorageItemInfo, String> treeKey() {
    return item -> String.valueOf(item.getPath()) + '|' + item.getName();
  }

  /** The items of both lists, each key once: the first list's item wins. */
  private static <T> List<T> distinctBy(
      final List<T> first, final List<T> second, final Function<T, String> key) {
    final var seen = new HashSet<String>();

    return Stream.concat(first.stream(), second.stream())
        .filter(item -> seen.add(key.apply(item)))
        .toList();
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
    return this.findStored(storagePath, repoName)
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
    return findRepoId(path)
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "The storage path "
                        + path.getPath()
                        + " names no repository to encrypt it for"));
  }

  private static Optional<UUID> findRepoId(final StoragePath path) {
    final UUID storageKey = path.getStorageKey();

    if (storageKey != null) {
      return Optional.of(storageKey);
    }

    for (final var segment : path.getPath().split("/", -1)) {
      if (UUID_SEGMENT.matcher(segment).matches()) {
        return Optional.of(UUID.fromString(segment));
      }
    }

    return Optional.empty();
  }

  /**
   * Moves the objects below {@code root} that are still stored under the names of the previous path
   * key of their repository to the names of its path key, their content encrypted again with its
   * current key (RPS-2952). One pass over the previous names: an object written under them by a
   * write that started before the rekey is found by the next pass, so a rekey repeats passes until
   * one moves nothing. An object that has a new name already, written during the rekey, is not
   * overwritten: only its previous name is deleted.
   *
   * @param repoName the name of the repository, for the wrapped strategy
   * @param root the repository ({@code StoragePath.of(repoId, "")}) or a direct path of it ({@code
   *     sbom/<repoId>/})
   * @param stopRequested asked before each object; the pass ends when it answers true
   * @param onMoved called after each object moved
   * @return the number of objects moved; 0 when the repository is not rekeyed
   */
  public long moveToCurrentNames(
      final String repoName,
      final StoragePath root,
      final BooleanSupplier stopRequested,
      final Runnable onMoved) {
    if (!this.isRekeyed(root)) {
      return 0;
    }

    final var moved = new AtomicLong();
    StorageTreeWalk.walk(
        root,
        directory -> this.findNamesInDirectory(this.previousMapper, directory).orElse(List.of()),
        null,
        stopRequested,
        (path, item) -> {
          if (this.moveToCurrentName(repoName, path)) {
            moved.incrementAndGet();
            onMoved.run();
          }
        });

    return moved.get();
  }

  private boolean moveToCurrentName(final String repoName, final StoragePath path) {
    try (var _ = this.lockObject(path)) {
      return this.moveUnlocked(repoName, path);
    }
  }

  /**
   * Moves the object to its new name if it still has its previous one; the caller holds its lock.
   *
   * @return whether the object had its previous name
   */
  private boolean moveUnlocked(final String repoName, final StoragePath path) {
    final var previous = this.delegate.get(this.previousMapper.toStored(path), repoName);

    if (previous.isEmpty()) {
      return false;
    }

    if (this.delegate.get(this.storedPath(path), repoName).isEmpty()) {
      try (var plaintext =
          new DecryptedResource(previous.get(), this.keys, null).getInputStream()) {
        this.encryptInto(repoName, path, plaintext);
      } catch (final IOException e) {
        throw new UncheckedIOException("The object to rekey cannot be read", e);
      }
    }

    this.discardNamed(this.previousMapper, path);

    return true;
  }

  /**
   * Deletes what is left under the previous names directly below {@code root}: the directories a
   * {@link #moveToCurrentNames} pass that moved nothing has emptied (RPS-2952).
   */
  public void deletePreviousNames(final StoragePath root) {
    if (!this.isRekeyed(root)) {
      return;
    }

    try (var _ = this.lockRepo(root)) {
      for (final var item :
          this.findNamesInDirectory(this.previousMapper, root).orElse(List.of())) {
        final var name = stripSlash(item.getName());

        if (!isNavigationEntry(name)) {
          this.discardNamed(
              this.previousMapper, StorageTreeWalk.child(root, name, item.isDirectory()));
        }
      }
    }
  }

  /**
   * Forgets a key that was deleted (RPS-2952: a finished rekey, a purge): the path cipher derived
   * from it is no longer kept in memory.
   */
  public void evictKey(final UUID keyId) {
    this.pathMapper.evictCipher(keyId);
    this.previousMapper.evictCipher(keyId);
  }

  /** Whether the repository of {@code path} is rekeyed: its objects may have their old names. */
  private boolean isRekeyed(final StoragePath path) {
    return findRepoId(path).flatMap(this.keys::findPreviousPathKey).isPresent();
  }

  private RekeyLocks.Held lockObject(final StoragePath path) {
    return this.isRekeyed(path)
        ? this.rekeyLocks.lockObject(repoIdOf(path), this.storedPath(path).getPath())
        : RekeyLocks.Held.NONE;
  }

  private RekeyLocks.Held lockRepo(final StoragePath path) {
    return this.isRekeyed(path) ? this.rekeyLocks.lockRepo(repoIdOf(path)) : RekeyLocks.Held.NONE;
  }

  /**
   * The keys of a repository with its previous path key as the path key, for the mapper of the
   * previous names (RPS-2952).
   */
  private static final class PreviousPathKeys implements RepoKeyProvider {

    private final RepoKeyProvider keys;

    PreviousPathKeys(final RepoKeyProvider keys) {
      this.keys = keys;
    }

    @Override
    public RepoKey getCurrentKey(final UUID repoId) {
      return this.keys.getCurrentKey(repoId);
    }

    @Override
    public RepoKey getKey(final UUID keyId) {
      return this.keys.getKey(keyId);
    }

    @Override
    public RepoKey getPathKey(final UUID repoId) {
      return this.keys
          .findPreviousPathKey(repoId)
          .orElseThrow(
              () -> new IllegalStateException("No rekey of repository " + repoId + " runs"));
    }
  }

  private static void closeQuietly(final InputStream in, final Exception cause) {
    try {
      in.close();
    } catch (final IOException e) {
      cause.addSuppressed(e);
    }
  }
}
