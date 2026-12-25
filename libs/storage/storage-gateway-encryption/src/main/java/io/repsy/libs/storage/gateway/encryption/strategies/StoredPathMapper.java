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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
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
 * <p>A segment is stored under its AES-SIV name when that name is at most {@value
 * PathSegmentCipher#HASHED_NAME_LENGTH} characters, or when it is at most {@value
 * PathSegmentCipher#MAX_SEGMENT_LENGTH} characters and the stored path below the repository stays
 * within {@value #SIV_PATH_BUDGET} characters with it. Any other segment is stored under its hashed
 * name ({@value PathSegmentCipher#HASHED_NAME_LENGTH} characters), whose name record beside it
 * holds the encrypted name for the listings. The choice depends only on the segment and the ones
 * above it, so a directory is stored under one name whatever lies below it, and every name a
 * protocol accepts fits: a long name costs no more than a hash, and past the budget no segment
 * costs more.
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

  /**
   * The length the stored path below the repository may reach with AES-SIV names that are longer
   * than a hashed name; past it, such names are hashed. Chosen so that the deepest paths of the
   * protocols at their limits (a Go module path of 512 characters with a version of 100) stay below
   * {@link #MAX_STORED_PATH_LENGTH}, while the paths of ordinary packages keep their SIV names and
   * need no name record.
   */
  static final int SIV_PATH_BUDGET = 400;

  /**
   * The name of the trash of a repository (RPS-2979), the first segment below it. Encrypted like
   * any other segment, so the storage shows no trash, no deletion time and no repository type;
   * {@link EncryptedStorageStrategy} refuses it as a path of its callers.
   */
  static final String TRASH_NAME = ".repsy-trash";

  /**
   * The segments of a trashed path before its own: the trash and the entry. Below them, the
   * segments are encrypted as if the entry were the repository, so a path keeps its stored names in
   * the trash and a delete moves a whole tree in one step.
   */
  static final int TRASH_DEPTH = 2;

  /**
   * What a trashed path may have on top of {@link #MAX_STORED_PATH_LENGTH}: the stored names of the
   * trash (38 characters) and of an entry (56), with their separators.
   */
  static final int TRASH_PATH_ALLOWANCE = 100;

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
  private final Function<StoragePath, Optional<byte[]>> nameRecordReader;
  private final Map<UUID, PathSegmentCipher> ciphersByKeyId = new ConcurrentHashMap<>();

  /**
   * @param nameRecordReader reads the content of the name record at a stored path, empty when there
   *     is none
   */
  StoredPathMapper(
      final RepoKeyProvider keys, final Function<StoragePath, Optional<byte[]>> nameRecordReader) {
    this.keys = keys;
    this.nameRecordReader = nameRecordReader;
  }

  /** The path the wrapped strategy stores {@code path} at. */
  StoragePath toStored(final StoragePath path) {
    final var anchored = Anchored.of(path);

    if (anchored == null) {
      return path;
    }

    final var mapped = this.map(anchored);
    final var storedPath =
        anchored.storedPath(
            mapped.relative(mapped.segments().size())
                + (anchored.trailingSlash() ? SEPARATOR : ""));

    final int maxLength =
        MAX_STORED_PATH_LENGTH + (anchored.isInTrash() ? TRASH_PATH_ALLOWANCE : 0);

    if (storedPath.getPath().length() > maxLength) {
      throw new InvalidStoragePathException(
          "The encrypted storage path is %d characters, above the %d a stored path can have"
              .formatted(storedPath.getPath().length(), maxLength));
    }

    return storedPath;
  }

  /** The name records of the hashed segments of {@code path}, from the top down. */
  List<NameRecord> nameRecordsOf(final StoragePath path) {
    final var anchored = Anchored.of(path);

    if (anchored == null) {
      return List.of();
    }

    final var mapped = this.map(anchored);
    final var records = new ArrayList<NameRecord>();

    for (int i = 0; i < mapped.segments().size(); i++) {
      final var segment = mapped.segments().get(i);

      if (segment.hashed()) {
        records.add(
            new NameRecord(
                mapped.nameRecordPath(i, segment.stored()),
                mapped.cipher().encryptToBytes(segment.name(), anchored.parentOf(i))));
      }
    }

    return records;
  }

  /** The stored path of the name record of the last segment of {@code path}, if it is hashed. */
  Optional<StoragePath> nameRecordPathOf(final StoragePath path) {
    final var anchored = Anchored.of(path);

    if (anchored == null || anchored.segments().isEmpty()) {
      return Optional.empty();
    }

    final var mapped = this.map(anchored);
    final int last = mapped.segments().size() - 1;
    final var segment = mapped.segments().get(last);

    return segment.hashed()
        ? Optional.of(mapped.nameRecordPath(last, segment.stored()))
        : Optional.empty();
  }

  /** The stored name of {@code name} next to the object at {@code sibling}. */
  String toStoredSiblingName(final StoragePath sibling, final String name) {
    final var anchored = Anchored.of(sibling);

    if (anchored == null || anchored.segments().isEmpty()) {
      return name;
    }

    return this.siblingSegment(anchored, name).stored();
  }

  /** The name record of {@code name} next to the object at {@code sibling}, if it is hashed. */
  Optional<NameRecord> siblingNameRecord(final StoragePath sibling, final String name) {
    final var anchored = Anchored.of(sibling);

    if (anchored == null || anchored.segments().isEmpty()) {
      return Optional.empty();
    }

    final var segment = this.siblingSegment(anchored, name);

    if (!segment.hashed()) {
      return Optional.empty();
    }

    final var mapped = this.map(anchored);
    final int index = anchored.segments().size() - 1;

    return Optional.of(
        new NameRecord(
            mapped.nameRecordPath(index, segment.stored()),
            mapped.cipher().encryptToBytes(name, anchored.parentOf(index))));
  }

  private StoredSegment siblingSegment(final Anchored anchored, final String name) {
    final var mapped = this.map(anchored);
    final int index = anchored.segments().size() - 1;

    return storedSegment(
        mapped.cipher(), name, anchored.parentOf(index), mapped.relative(index).length());
  }

  /** The names in the directory {@code directory} in plaintext, without the ones that are not. */
  List<StorageItemInfo> namesInDirectory(
      final StoragePath directory, final List<StorageItemInfo> items) {
    final var anchored = Anchored.of(directory);

    if (anchored == null) {
      return items;
    }

    final var resolver = new Resolver(this.map(anchored));
    final int depth = anchored.segments().size();

    return items.stream()
        .flatMap(
            item ->
                resolver
                    .listedName(depth, item.getName())
                    .map(name -> copy(item, name, resolver.plainPath(item.getPath())))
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

    final var resolver = new Resolver(this.map(anchored));
    final int depth = anchored.segments().size();

    return files.stream()
        .flatMap(
            file ->
                resolver
                    .listedName(depth, file.name())
                    .map(name -> new StaleFile(name, file.size()))
                    .stream())
        .toList();
  }

  /**
   * The items of a tree listing under {@code root} with their paths and names in plaintext. A path
   * is located by the repository segment it holds, whatever the backend puts in front of it; an
   * item whose names do not decrypt, a name record among them, is left out.
   */
  List<StorageItemInfo> itemsInTree(final StoragePath root, final List<StorageItemInfo> items) {
    final var anchored = Anchored.of(root);

    if (anchored == null) {
      return items;
    }

    final var resolver = new Resolver(this.map(anchored));
    final var result = new ArrayList<StorageItemInfo>(items.size());

    for (final var item : items) {
      resolver.treeItem(item).ifPresent(result::add);
    }

    return result;
  }

  /** {@code items} in the order of a directory listing: directories first, by name. */
  static List<StorageItemInfo> sortListing(final List<StorageItemInfo> items) {
    return items.stream().sorted(DIRECTORIES_FIRST_BY_NAME).toList();
  }

  /**
   * The parent under which the segment after {@code names} is encrypted: their path, or in the
   * trash, the part of it below the entry.
   */
  private static String contextParent(final List<String> names) {
    return String.join(SEPARATOR, names.subList(contextStartOf(names, names.size()), names.size()));
  }

  private static int contextStartOf(final List<String> names, final int index) {
    return isTrash(names) && index >= TRASH_DEPTH ? TRASH_DEPTH : 0;
  }

  private static boolean isTrash(final List<String> names) {
    return !names.isEmpty() && TRASH_NAME.equals(names.getFirst());
  }

  /**
   * The repository (or the direct path naming it) {@code path} lies in, as a directory: {@code
   * StoragePath.of(repoId, "")} or {@code sbom/<repoId>/}; empty for a path that names none.
   */
  static Optional<StoragePath> anchorOf(final StoragePath path) {
    final var anchored = Anchored.of(path);

    return anchored == null ? Optional.empty() : Optional.of(anchored.storedPath(""));
  }

  /** Whether {@code path} names the repository itself, nothing below it. */
  static boolean isAnchor(final StoragePath path) {
    final var anchored = Anchored.of(path);

    return anchored != null && anchored.segments().isEmpty();
  }

  /** Whether {@code path} lies in the trash of its repository, or is the trash. */
  static boolean isInTrash(final StoragePath path) {
    final var anchored = Anchored.of(path);

    return anchored != null && anchored.isInTrash();
  }

  /** The trash of the repository of {@code path}, as a directory. */
  static StoragePath trashOf(final StoragePath path) {
    return requireAnchored(path).storedPath(TRASH_NAME + SEPARATOR);
  }

  /** The entry {@code entry} of the trash of the repository of {@code path}, as a directory. */
  static StoragePath trashEntryOf(final StoragePath path, final String entry) {
    return requireAnchored(path).storedPath(TRASH_NAME + SEPARATOR + entry + SEPARATOR);
  }

  /** The path {@code path} has in the entry {@code entry} of the trash of its repository. */
  static StoragePath inTrashEntry(final StoragePath path, final String entry) {
    final var anchored = requireAnchored(path);
    final var below = String.join(SEPARATOR, anchored.segments());

    return anchored.storedPath(
        TRASH_NAME
            + SEPARATOR
            + entry
            + SEPARATOR
            + below
            + (anchored.trailingSlash() ? SEPARATOR : ""));
  }

  /**
   * Whether the plaintext path of a tree item lies in the trash: the segment after the repository
   * {@code repoId} is the trash.
   */
  static boolean isTrashItemPath(final @Nullable String plainPath, final UUID repoId) {
    if (plainPath == null) {
      return false;
    }

    final String repo = repoId.toString();
    final int start = repoSegmentIndex(plainPath, repo);

    if (start < 0 || start + repo.length() >= plainPath.length()) {
      return false;
    }

    final String below = plainPath.substring(start + repo.length() + 1);

    return below.equals(TRASH_NAME) || below.startsWith(TRASH_NAME + SEPARATOR);
  }

  private static Anchored requireAnchored(final StoragePath path) {
    final var anchored = Anchored.of(path);

    if (anchored == null) {
      throw new IllegalArgumentException(
          "The storage path " + path.getPath() + " names no repository");
    }

    return anchored;
  }

  /** Forgets the cipher of a key that was deleted (RPS-2952). */
  void evictCipher(final UUID keyId) {
    this.ciphersByKeyId.remove(keyId);
  }

  /** Whether the last segment of a stored name or path is a name record. */
  static boolean isNameRecord(final String stored) {
    return PathSegmentCipher.isNameRecord(lastSegment(stripTrailingSeparator(stored)));
  }

  private Mapped map(final Anchored anchored) {
    final var cipher = this.cipher(anchored.repoId());
    final var segments = new ArrayList<StoredSegment>(anchored.segments().size());
    int length = 0;

    for (int i = 0; i < anchored.segments().size(); i++) {
      final int contextStart = anchored.contextStart(i);

      if (i == contextStart) {
        length = 0;
      }

      final var segment =
          storedSegment(cipher, anchored.segments().get(i), anchored.parentOf(i), length);
      segments.add(segment);
      length += (i == contextStart ? 0 : 1) + segment.stored().length();
    }

    return new Mapped(anchored, cipher, List.copyOf(segments));
  }

  /**
   * The stored segment of {@code name} under {@code parent}, whose stored path below the repository
   * is {@code storedParentLength} characters long.
   */
  private static StoredSegment storedSegment(
      final PathSegmentCipher cipher,
      final String name,
      final String parent,
      final int storedParentLength) {
    final long sivLength =
        PathSegmentCipher.encodedLength(name.getBytes(StandardCharsets.UTF_8).length);
    final boolean hashed =
        sivLength > PathSegmentCipher.HASHED_NAME_LENGTH
            && (sivLength > PathSegmentCipher.MAX_SEGMENT_LENGTH
                || storedParentLength + 1L + sivLength > SIV_PATH_BUDGET);

    return new StoredSegment(
        name, hashed ? cipher.hashedName(name, parent) : cipher.encrypt(name, parent), hashed);
  }

  private static String child(final String parent, final String name) {
    return parent.isEmpty() ? name : parent + SEPARATOR + name;
  }

  private static boolean isSeparator(final char c) {
    return c == '/' || c == '\\';
  }

  private static String stripTrailingSeparator(final String name) {
    return name.endsWith(SEPARATOR) ? name.substring(0, name.length() - 1) : name;
  }

  private static String lastSegment(final String path) {
    int index = path.length() - 1;

    while (index >= 0 && !isSeparator(path.charAt(index))) {
      index--;
    }

    return path.substring(index + 1);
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

  /** A name record to write: its stored path and the encrypted name it holds. */
  static final class NameRecord {

    private final StoragePath path;
    private final byte[] content;

    NameRecord(final StoragePath path, final byte[] content) {
      this.path = path;
      this.content = content.clone();
    }

    StoragePath path() {
      return this.path;
    }

    byte[] content() {
      return this.content.clone();
    }
  }

  /** A segment below the repository: its plaintext name and the name it is stored under. */
  private record StoredSegment(String name, String stored, boolean hashed) {}

  /** A path with its segments mapped to their stored names. */
  private record Mapped(Anchored anchored, PathSegmentCipher cipher, List<StoredSegment> segments) {

    /** The stored path below the repository of the first {@code count} segments. */
    String relative(final int count) {
      final var stored = new ArrayList<String>(count);

      for (int i = 0; i < count; i++) {
        stored.add(this.segments.get(i).stored());
      }

      return String.join(SEPARATOR, stored);
    }

    /** The stored path of the name record of the stored name {@code stored} at {@code index}. */
    StoragePath nameRecordPath(final int index, final String stored) {
      return this.anchored.storedPath(
          child(this.relative(index), stored + PathSegmentCipher.NAME_RECORD_SUFFIX));
    }
  }

  /**
   * Reads the names of one listing back, each name record at most once: a listing names the same
   * hashed directories again and again in its paths.
   */
  private final class Resolver {

    private final Mapped root;
    private final Map<String, Optional<String>> hashedNames = new HashMap<>();

    Resolver(final Mapped root) {
      this.root = root;
    }

    /** A name listed in the directory {@code depth} segments below the repository. */
    Optional<String> listedName(final int depth, final String stored) {
      final String parent = this.root.anchored().parentOf(depth);
      final String storedParent = this.root.relative(depth);

      if (stored.endsWith(SEPARATOR)) {
        return this.name(storedParent, stripTrailingSeparator(stored), parent)
            .map(name -> name + SEPARATOR);
      }

      return this.name(storedParent, stored, parent);
    }

    /**
     * The plaintext name of the stored name {@code stored} in the stored directory {@code
     * storedParent} (below the repository), whose plaintext path is {@code parent}; empty for a
     * name record and for a name that does not decrypt.
     */
    Optional<String> name(final String storedParent, final String stored, final String parent) {
      if (PathSegmentCipher.isNameRecord(stored)) {
        return Optional.empty();
      }

      if (!PathSegmentCipher.isHashedName(stored)) {
        return this.root.cipher().decrypt(stored, parent);
      }

      final var recordPath =
          this.root
              .anchored()
              .storedPath(child(storedParent, stored + PathSegmentCipher.NAME_RECORD_SUFFIX));

      return this.hashedNames.computeIfAbsent(
          recordPath.getPath(),
          _ ->
              StoredPathMapper.this
                  .nameRecordReader
                  .apply(recordPath)
                  .flatMap(content -> this.root.cipher().decrypt(content, parent))
                  .filter(name -> this.root.cipher().hashedName(name, parent).equals(stored)));
    }

    @Nullable String plainPath(final @Nullable String storedPath) {
      return storedPath == null ? null : this.decryptBelowRepo(storedPath).orElse(null);
    }

    Optional<StorageItemInfo> treeItem(final StorageItemInfo item) {
      final String storedPath = item.getPath();
      final Optional<String> path =
          storedPath == null ? Optional.empty() : this.decryptBelowRepo(storedPath);

      if (storedPath != null && path.isEmpty()) {
        return Optional.empty();
      }

      return this.treeName(item.getName(), storedPath, path)
          .map(name -> copy(item, name, path.orElse(null)));
    }

    /**
     * The plaintext name of a tree item: a whole key decrypted like a path, else the last segment
     * of the decrypted path, else the name as it is (a segment at or above the repository).
     */
    private Optional<String> treeName(
        final String storedName, final @Nullable String storedPath, final Optional<String> path) {
      if (storedName.contains(SEPARATOR)) {
        return this.decryptBelowRepo(storedName);
      }

      return path.filter(p -> !p.equals(storedPath))
          .map(StoredPathMapper::lastSegment)
          .or(() -> Optional.of(storedName));
    }

    /**
     * {@code stored} with the segments after its repository segment decrypted, {@code stored}
     * itself when it holds no repository segment, or empty when a segment does not decrypt.
     */
    private Optional<String> decryptBelowRepo(final String stored) {
      final String repo = this.root.anchored().repoId().toString();
      final int start = repoSegmentIndex(stored, repo);

      if (start < 0) {
        return Optional.of(stored);
      }

      final int end = start + repo.length();

      if (end == stored.length()) {
        return Optional.of(stored);
      }

      return this.decryptSegments(
          stored.substring(0, end), stored.substring(end + 1), stored.charAt(end));
    }

    /**
     * {@code prefix} followed by the segments of {@code stored}, split at {@code separator}, each
     * decrypted under the plaintext path of the ones before it; empty when one does not decrypt.
     */
    private Optional<String> decryptSegments(
        final String prefix, final String stored, final char separator) {
      final var plain = new StringBuilder(prefix);
      final var names = new ArrayList<String>();
      final var storedParent = new StringBuilder();

      for (final String segment : stored.split(Pattern.quote(String.valueOf(separator)), -1)) {
        plain.append(separator);

        if (!segment.isEmpty()) {
          final var name = this.name(storedParent.toString(), segment, contextParent(names));

          if (name.isEmpty()) {
            return Optional.empty();
          }

          plain.append(name.get());
          names.add(name.get());
          storedParent.append(storedParent.isEmpty() ? "" : SEPARATOR).append(segment);
        }
      }

      return Optional.of(plain.toString());
    }
  }

  /**
   * A path split at its repository: the plaintext prefix up to and including the repository
   * segment, and the non-empty segments below it.
   */
  private record Anchored(
      String prefix, UUID repoId, boolean direct, List<String> segments, boolean trailingSlash) {

    static @Nullable Anchored of(final StoragePath path) {
      final UUID storageKey = path.getStorageKey();

      if (storageKey != null) {
        final String relative = path.getRelativePath().getPath();
        return new Anchored(
            storageKey.toString(),
            storageKey,
            false,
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
              true,
              segments(all, i + 1),
              i + 1 < all.length && direct.endsWith(SEPARATOR));
        }
      }

      return null;
    }

    /**
     * The plaintext path the segment at {@code index} is encrypted under: the path of its parent,
     * or in the trash, of its parent below the entry.
     */
    String parentOf(final int index) {
      return String.join(SEPARATOR, this.segments.subList(this.contextStart(index), index));
    }

    /** The index of the first segment of the context of the segment at {@code index}. */
    int contextStart(final int index) {
      return contextStartOf(this.segments, index);
    }

    /** Whether the path lies in the trash of its repository. */
    boolean isInTrash() {
      return isTrash(this.segments);
    }

    /** The stored path whose part below the repository is {@code relative}. */
    StoragePath storedPath(final String relative) {
      if (!this.direct) {
        return StoragePath.of(this.repoId, relative);
      }

      return StoragePath.ofPath(
          relative.isEmpty() || relative.equals(SEPARATOR)
              ? this.prefix + relative
              : this.prefix + SEPARATOR + relative);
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
