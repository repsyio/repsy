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
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.dtos.TrashCleanupResult;
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.libs.storage.gateway.encryption.dtos.TrashEntry;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The trash of {@link EncryptedStorageStrategy} (RPS-2979). A delete moves what it removes into an
 * entry of the trash of its repository, {@code <repo>/.repsy-trash/<deletion time>-<random>/<path
 * below the repository>}, and every one of these segments is encrypted like the live ones, so the
 * storage holds no trash prefix in plaintext: no repository type, no deletion date or time. The
 * wrapped strategy's own trash ({@code <type>/trash/<date>/<timestamp>/...}) is not used any more.
 *
 * <p>Below the entry the names are the ones the path had before (see {@link StoredPathMapper}), so
 * a delete is one {@link StorageStrategy#move} of the stored tree, a restore one move back, and a
 * rekey moves the trash with the rest of the repository. The purge reads the deletion time from the
 * decrypted name of each entry and {@linkplain StorageStrategy#erase erases} the expired ones.
 */
final class EncryptedTrash {

  private static final Pattern UUID_SEGMENT =
      Pattern.compile(
          "\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}");

  private static final String SEPARATOR = "/";
  private static final String ENTRY_SEPARATOR = "-";
  private static final int ENTRY_RANDOM_BYTES = 6;
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final System.Logger LOGGER = System.getLogger(EncryptedTrash.class.getName());

  private final StorageStrategy delegate;
  private final Duration retention;
  private final Consumer<StoredPathMapper.NameRecord> nameRecordWriter;

  EncryptedTrash(
      final StorageStrategy delegate,
      final Duration retention,
      final Consumer<StoredPathMapper.NameRecord> nameRecordWriter) {
    this.delegate = delegate;
    this.retention = retention;
    this.nameRecordWriter = nameRecordWriter;
  }

  /** Whether the wrapped strategy can hold this trash; when it cannot, deletes use its own. */
  boolean isEnabled() {
    return this.delegate.canMoveAndErase();
  }

  /**
   * Moves the object or directory at {@code path}, under the names of {@code mapper}, into a new
   * entry of the trash.
   */
  void moveToTrash(final StoredPathMapper mapper, final StoragePath path, final Instant now) {
    final var entry = newEntryId(now);
    final var trashed = StoredPathMapper.inTrashEntry(path, entry);
    mapper.nameRecordsOf(trashed).forEach(this.nameRecordWriter);
    this.delegate.move(mapper.toStored(path), mapper.toStored(trashed));
    mapper.nameRecordPathOf(path).ifPresent(this.delegate::erase);
  }

  /**
   * Moves everything of the repository {@code anchor} but its trash into a new entry of the trash,
   * under the names of {@code mappers}' first.
   *
   * @param mappers the mappers whose trash names the repository may hold, the current one first
   */
  void moveAnchorToTrash(
      final List<StoredPathMapper> mappers, final StoragePath anchor, final Instant now) {
    final var mapper = mappers.getFirst();
    final var storedAnchor = mapper.toStored(anchor);
    final var storedEntry = mapper.toStored(StoredPathMapper.trashEntryOf(anchor, newEntryId(now)));
    final var trashNames = trashNames(mappers, anchor);

    for (final var item : this.listOrEmpty(storedAnchor)) {
      final var name = stripSlash(item.getName());

      if (!trashNames.contains(name) && !StorageTreeWalk.isNavigationEntry(name)) {
        this.delegate.move(child(storedAnchor, name), child(storedEntry, name));
      }
    }
  }

  /**
   * Removes the object or directory at {@code path}, under the names of {@code mapper}, for good.
   */
  void erase(final StoredPathMapper mapper, final StoragePath path) {
    this.delegate.erase(mapper.toStored(path));
    mapper.nameRecordPathOf(path).ifPresent(this.delegate::erase);
  }

  /** The entries of the trash of the repository of {@code anchor}, under the names of mapper. */
  List<TrashEntry> entries(final StoredPathMapper mapper, final StoragePath anchor) {
    final var trash = StoredPathMapper.trashOf(anchor);

    return mapper.namesInDirectory(trash, this.listOrEmpty(mapper.toStored(trash))).stream()
        .filter(StorageItemInfo::isDirectory)
        .flatMap(item -> parseEntry(stripSlash(item.getName())).stream())
        .toList();
  }

  /**
   * Moves what the entry {@code entryId} holds back to where it was, replacing what is there now,
   * and removes the entry.
   *
   * @return whether the trash had such an entry
   */
  boolean restore(final StoredPathMapper mapper, final StoragePath anchor, final String entryId) {
    final var storedAnchor = mapper.toStored(anchor);
    final var storedEntry = mapper.toStored(StoredPathMapper.trashEntryOf(anchor, entryId));
    final var items = this.listOrEmpty(storedEntry);

    if (items.isEmpty()) {
      return false;
    }

    for (final var item : items) {
      final var name = stripSlash(item.getName());

      if (!StorageTreeWalk.isNavigationEntry(name)) {
        this.delegate.move(child(storedEntry, name), child(storedAnchor, name));
      }
    }

    this.delegate.erase(storedEntry);

    return true;
  }

  /**
   * Erases the entries of every repository whose retention is over.
   *
   * @param mappers the mappers whose names the trash of a repository may have: the current one, and
   *     the previous one while the repository is rekeyed
   */
  TrashCleanupResult purgeExpired(
      final Instant now,
      final Predicate<UUID> hasKey,
      final Function<StoragePath, List<StoredPathMapper>> mappers) {
    final var threshold = now.minus(this.retention);
    var result = TrashCleanupResult.EMPTY;

    for (final var anchor : this.anchors()) {
      result = result.plus(this.purgeRepository(anchor, threshold, hasKey, mappers));
    }

    return result;
  }

  /**
   * Purges the expired entries of one repository. A repository without a key has stored nothing
   * encrypted, so it has no trash. A repository whose key cannot be read is left for the next run,
   * so that it does not stop the purge of the others.
   */
  private TrashCleanupResult purgeRepository(
      final StoragePath anchor,
      final Instant threshold,
      final Predicate<UUID> hasKey,
      final Function<StoragePath, List<StoredPathMapper>> mappers) {
    final var repoId = EncryptedStorageStrategy.repoIdOf(anchor);
    var result = TrashCleanupResult.EMPTY;

    try {
      if (hasKey.test(repoId)) {
        for (final var mapper : mappers.apply(anchor)) {
          result = result.plus(this.purgeAnchor(mapper, anchor, threshold));
        }
      }
    } catch (final RuntimeException e) {
      LOGGER.log(
          System.Logger.Level.WARNING,
          "The trash of repository " + repoId + " was not purged and is tried again later",
          e);
    }

    return result;
  }

  private TrashCleanupResult purgeAnchor(
      final StoredPathMapper mapper, final StoragePath anchor, final Instant threshold) {
    var result = TrashCleanupResult.EMPTY;

    for (final var entry : this.entries(mapper, anchor)) {
      if (entry.deletedAt().isBefore(threshold)) {
        result =
            result.plus(
                this.delegate.erase(
                    mapper.toStored(StoredPathMapper.trashEntryOf(anchor, entry.id()))));
      }
    }

    return result;
  }

  /**
   * The repositories of the wrapped strategy: the directories at its root that are named by a
   * repository id, and the ones one level below (a direct path such as {@code sbom/<repoId>}).
   */
  private List<StoragePath> anchors() {
    final var anchors = new ArrayList<StoragePath>();

    for (final var item : this.listOrEmpty(StoragePath.of())) {
      final var name = stripSlash(item.getName());

      if (!item.isDirectory() || StorageTreeWalk.isNavigationEntry(name)) {
        continue;
      }

      if (isRepoId(name)) {
        anchors.add(StoragePath.of(UUID.fromString(name), ""));
      } else {
        this.directAnchorsIn(name, anchors);
      }
    }

    return anchors;
  }

  private void directAnchorsIn(final String directory, final List<StoragePath> anchors) {
    for (final var item : this.listOrEmpty(StoragePath.ofPath(directory))) {
      final var name = stripSlash(item.getName());

      if (item.isDirectory() && isRepoId(name)) {
        anchors.add(StoragePath.ofPath(directory + SEPARATOR + name));
      }
    }
  }

  private static boolean isRepoId(final String name) {
    return UUID_SEGMENT.matcher(name).matches();
  }

  private List<StorageItemInfo> listOrEmpty(final StoragePath directory) {
    try {
      return this.delegate.listDirectoryContents(directory);
    } catch (final ItemNotFoundException _) {
      return List.of();
    }
  }

  /** A new entry name: the deletion time in epoch milliseconds and a random part. */
  static String newEntryId(final Instant now) {
    final var random = new byte[ENTRY_RANDOM_BYTES];
    RANDOM.nextBytes(random);

    return now.toEpochMilli() + ENTRY_SEPARATOR + HexFormat.of().formatHex(random);
  }

  /** The entry an entry name stands for; empty for a name that is not one. */
  static Optional<TrashEntry> parseEntry(final String name) {
    final int separator = name.indexOf(ENTRY_SEPARATOR);

    if (separator <= 0) {
      return Optional.empty();
    }

    try {
      return Optional.of(
          new TrashEntry(name, Instant.ofEpochMilli(Long.parseLong(name.substring(0, separator)))));
    } catch (final NumberFormatException _) {
      return Optional.empty();
    }
  }

  /** The stored names of the trash of {@code anchor} under {@code mappers}. */
  private static Set<String> trashNames(
      final List<StoredPathMapper> mappers, final StoragePath anchor) {
    return mappers.stream()
        .map(mapper -> lastSegment(mapper.toStored(StoredPathMapper.trashOf(anchor))))
        .collect(Collectors.toSet());
  }

  private static StoragePath child(final StoragePath directory, final String name) {
    return StorageTreeWalk.child(directory, name, false);
  }

  private static String lastSegment(final StoragePath path) {
    final var trimmed = stripSlash(path.getPath());

    return trimmed.substring(trimmed.lastIndexOf('/') + 1);
  }

  private static String stripSlash(final String name) {
    return StorageTreeWalk.stripSlash(name);
  }
}
