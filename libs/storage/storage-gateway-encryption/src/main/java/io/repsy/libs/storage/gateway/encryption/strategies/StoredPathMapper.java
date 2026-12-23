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

import io.repsy.libs.storage.core.dtos.StaleFile;
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.exceptions.InvalidStoragePathException;
import io.repsy.libs.storage.gateway.encryption.contracts.RepoKeyProvider;
import io.repsy.libs.storage.gateway.encryption.format.PathSegmentCipher;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Maps the paths of {@link EncryptedStorageStrategy} to the stored ones and the names of the
 * listings back (RPS-2967). The segments up to the repository stay as they are: the storage key of
 * a repository path, and for a direct path ({@code sbom/<repoId>/...}) everything up to and
 * including the first segment that is a UUID. A rename or a transfer of a repository therefore
 * moves no object. Every segment below the repository is encrypted by the {@link PathSegmentCipher}
 * of the repository's path key, with the plaintext path of its parent as the associated data.
 *
 * <p>A path that names no repository (the storage root, {@code sbom}) is stored as it is: what lies
 * there are repository directories, whose names are UUIDs.
 */
final class StoredPathMapper {

  /**
   * The longest stored path, in characters. S3 allows 1024 bytes per key; the rest is left for what
   * a backend puts in front of the path: a base path, the account prefix of the Repsy Cloud storage
   * and the trash prefix ({@code trash/<date>/<timestamp>/}, about 45 characters).
   */
  static final int MAX_STORED_PATH_LENGTH = 850;

  private static final Pattern UUID_SEGMENT =
      Pattern.compile(
          "\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}");

  /**
   * The order of a directory listing: the wrapped strategy sorted the stored names, so the
   * plaintext names are sorted again, directories first as the file system lists them.
   */
  private static final Comparator<StorageItemInfo> DIRECTORIES_FIRST_BY_NAME =
      Comparator.comparing((StorageItemInfo item) -> !item.isDirectory())
          .thenComparing(StorageItemInfo::getName);

  private static final String SEPARATOR = "/";
  private static final String INVALID_STORAGE_PATH = "invalidStoragePath";

  private final RepoKeyProvider keys;
  private final Map<UUID, PathSegmentCipher> ciphersByKeyId = new ConcurrentHashMap<>();

  StoredPathMapper(final RepoKeyProvider keys) {
    this.keys = keys;
  }

  /** The path the wrapped strategy stores {@code path} at. */
  StoragePath toStored(final StoragePath path) {
    final var anchored = Anchored.of(path);

    if (anchored == null) {
      return path;
    }

    final var cipher = this.cipher(anchored.repoId());
    final var stored = new ArrayList<String>(anchored.segments().size());

    for (int i = 0; i < anchored.segments().size(); i++) {
      stored.add(cipher.encrypt(anchored.segments().get(i), anchored.parentOf(i)));
    }

    final String relative =
        String.join(SEPARATOR, stored) + (anchored.trailingSlash() ? SEPARATOR : "");
    final UUID storageKey = path.getStorageKey();
    final var storedPath =
        storageKey == null
            ? StoragePath.ofPath(joinDirect(anchored.prefix(), relative))
            : StoragePath.of(storageKey, relative);

    if (storedPath.getPath().length() > MAX_STORED_PATH_LENGTH) {
      throw new InvalidStoragePathException(
          "The encrypted storage path is %d characters, above the %d a stored path can have"
              .formatted(storedPath.getPath().length(), MAX_STORED_PATH_LENGTH));
    }

    return storedPath;
  }

  private static String joinDirect(final String prefix, final String relative) {
    return relative.isEmpty() || relative.equals(SEPARATOR)
        ? prefix + relative
        : prefix + SEPARATOR + relative;
  }

  /** The stored name of {@code name} next to the object at {@code sibling}. */
  String toStoredSiblingName(final StoragePath sibling, final String name) {
    final var anchored = Anchored.of(sibling);

    if (anchored == null || anchored.segments().isEmpty()) {
      return name;
    }

    return this.cipher(anchored.repoId())
        .encrypt(name, anchored.parentOf(anchored.segments().size() - 1));
  }

  /** The names in the directory {@code directory} in plaintext, without the ones that are not. */
  List<StorageItemInfo> namesInDirectory(
      final StoragePath directory, final List<StorageItemInfo> items) {
    final var anchored = Anchored.of(directory);

    if (anchored == null) {
      return items;
    }

    final var cipher = this.cipher(anchored.repoId());
    final var parent = anchored.parentOf(anchored.segments().size());

    return items.stream()
        .flatMap(
            item ->
                decryptName(cipher, item.getName(), parent)
                    .map(name -> copy(item, name, this.plainPath(anchored, item.getPath())))
                    .stream())
        .sorted(DIRECTORIES_FIRST_BY_NAME)
        .toList();
  }

  /** The stale files of the directory {@code directory} by their plaintext names. */
  List<StaleFile> staleFilesInDirectory(final StoragePath directory, final List<StaleFile> files) {
    final var anchored = Anchored.of(directory);

    if (anchored == null) {
      return files;
    }

    final var cipher = this.cipher(anchored.repoId());
    final var parent = anchored.parentOf(anchored.segments().size());

    return files.stream()
        .flatMap(
            file ->
                cipher
                    .decrypt(file.name(), parent)
                    .map(n -> new StaleFile(n, file.size()))
                    .stream())
        .toList();
  }

  /**
   * The items of a tree listing under {@code root} with their paths and names in plaintext. A path
   * is located by the repository segment it holds, whatever the backend puts in front of it; an
   * item whose names do not decrypt is left out.
   */
  List<StorageItemInfo> itemsInTree(final StoragePath root, final List<StorageItemInfo> items) {
    final var anchored = Anchored.of(root);

    if (anchored == null) {
      return items;
    }

    final var result = new ArrayList<StorageItemInfo>(items.size());

    for (final var item : items) {
      this.treeItem(anchored, item).ifPresent(result::add);
    }

    return result;
  }

  private Optional<StorageItemInfo> treeItem(final Anchored anchored, final StorageItemInfo item) {
    final String storedPath = item.getPath();
    final Optional<String> path =
        storedPath == null ? Optional.empty() : this.decryptBelowRepo(anchored, storedPath);

    if (storedPath != null && path.isEmpty()) {
      return Optional.empty();
    }

    return this.treeName(anchored, item.getName(), storedPath, path)
        .map(name -> copy(item, name, path.orElse(null)));
  }

  /**
   * The plaintext name of a tree item: a whole key decrypted like a path, else the last segment of
   * the decrypted path, else the name as it is (a segment at or above the repository).
   */
  private Optional<String> treeName(
      final Anchored anchored,
      final String storedName,
      final @Nullable String storedPath,
      final Optional<String> path) {
    if (storedName.contains(SEPARATOR)) {
      return this.decryptBelowRepo(anchored, storedName);
    }

    return path.filter(p -> !p.equals(storedPath))
        .map(StoredPathMapper::lastSegment)
        .or(() -> Optional.of(storedName));
  }

  private @Nullable String plainPath(final Anchored anchored, final @Nullable String storedPath) {
    return storedPath == null ? null : this.decryptBelowRepo(anchored, storedPath).orElse(null);
  }

  /**
   * {@code stored} with the segments after its repository segment decrypted, {@code stored} itself
   * when it holds no repository segment, or empty when a segment does not decrypt.
   */
  private Optional<String> decryptBelowRepo(final Anchored anchored, final String stored) {
    final String repo = anchored.repoId().toString();
    final int start = repoSegmentIndex(stored, repo);

    if (start < 0) {
      return Optional.of(stored);
    }

    final int end = start + repo.length();

    if (end == stored.length()) {
      return Optional.of(stored);
    }

    return decryptSegments(
        this.cipher(anchored.repoId()),
        stored.substring(0, end),
        stored.substring(end + 1),
        stored.charAt(end));
  }

  /**
   * {@code prefix} followed by the segments of {@code stored}, split at {@code separator}, each
   * decrypted under the plaintext path of the ones before it; empty when one does not decrypt.
   */
  private static Optional<String> decryptSegments(
      final PathSegmentCipher cipher,
      final String prefix,
      final String stored,
      final char separator) {
    final var plain = new StringBuilder(prefix);
    final var parent = new StringBuilder();

    for (final String segment : stored.split(Pattern.quote(String.valueOf(separator)), -1)) {
      plain.append(separator);

      if (!segment.isEmpty()) {
        final var name = cipher.decrypt(segment, parent.toString());

        if (name.isEmpty()) {
          return Optional.empty();
        }

        plain.append(name.get());
        parent.append(parent.isEmpty() ? "" : SEPARATOR).append(name.get());
      }
    }

    return Optional.of(plain.toString());
  }

  /** Where the segment {@code repo} starts in {@code path}, or -1. */
  private static int repoSegmentIndex(final String path, final String repo) {
    for (int index = path.indexOf(repo); index >= 0; index = path.indexOf(repo, index + 1)) {
      final int end = index + repo.length();

      if ((index == 0 || isSeparator(path.charAt(index - 1)))
          && (end == path.length() || isSeparator(path.charAt(end)))) {
        return index;
      }
    }

    return -1;
  }

  private static boolean isSeparator(final char c) {
    return c == '/' || c == '\\';
  }

  private static String lastSegment(final String path) {
    int index = path.length() - 1;

    while (index >= 0 && !isSeparator(path.charAt(index))) {
      index--;
    }

    return path.substring(index + 1);
  }

  /** A listed name: a directory name may end with a slash, which is kept. */
  private static Optional<String> decryptName(
      final PathSegmentCipher cipher, final String stored, final String parent) {
    if (stored.endsWith(SEPARATOR)) {
      return cipher
          .decrypt(stored.substring(0, stored.length() - 1), parent)
          .map(name -> name + SEPARATOR);
    }

    return cipher.decrypt(stored, parent);
  }

  private static StorageItemInfo copy(
      final StorageItemInfo item, final String name, final @Nullable String path) {
    return StorageItemInfo.builder()
        .name(name)
        .createdAt(item.getCreatedAt())
        .size(item.getSize())
        .directory(item.isDirectory())
        .path(path)
        .build();
  }

  private PathSegmentCipher cipher(final UUID repoId) {
    final var key = this.keys.getPathKey(repoId);

    return this.ciphersByKeyId.computeIfAbsent(key.keyId(), _ -> new PathSegmentCipher(key.key()));
  }

  /**
   * A path split at its repository: the plaintext prefix up to and including the repository
   * segment, and the non-empty segments below it.
   */
  private record Anchored(
      String prefix, UUID repoId, List<String> segments, boolean trailingSlash) {

    static @Nullable Anchored of(final StoragePath path) {
      final UUID storageKey = path.getStorageKey();

      if (storageKey != null) {
        final String relative = path.getRelativePath().getPath();
        return new Anchored(
            storageKey.toString(),
            storageKey,
            segments(relative.split(SEPARATOR, -1), 0),
            relative.endsWith(SEPARATOR));
      }

      final String direct = path.getPath();
      final String[] all = direct.split(SEPARATOR, -1);

      for (int i = 0; i < all.length; i++) {
        if (UUID_SEGMENT.matcher(all[i]).matches()) {
          return new Anchored(
              String.join(SEPARATOR, List.of(all).subList(0, i + 1)),
              UUID.fromString(all[i]),
              segments(all, i + 1),
              i + 1 < all.length && direct.endsWith(SEPARATOR));
        }
      }

      return null;
    }

    /** The plaintext path of the parent of the segment at {@code index}. */
    String parentOf(final int index) {
      return String.join(SEPARATOR, this.segments.subList(0, index));
    }

    private static List<String> segments(final String[] all, final int from) {
      final var segments = new ArrayList<String>(all.length);

      for (int i = from; i < all.length; i++) {
        final String segment = all[i];

        if (segment.equals(".") || segment.equals("..")) {
          throw new InvalidStoragePathException(INVALID_STORAGE_PATH);
        }

        if (!segment.isEmpty()) {
          segments.add(segment);
        }
      }

      return List.copyOf(segments);
    }
  }
}
