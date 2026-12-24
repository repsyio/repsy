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
package io.repsy.os.shared.storage.utils;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.exceptions.StorageUnavailableException;
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.libs.storage.gateway.encryption.strategies.StorageTreeWalk;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;

/**
 * Copies the objects of one part of a storage migration (RPS-2970) from the current storage to the
 * encrypted target, in path order ({@link StorageTreeWalk}, the walk the rekey of RPS-2952 moves
 * its objects with), from after a cursor on. Every object is verified: the SHA-256 of the plaintext
 * read from the source is compared with the one of the plaintext read back from the target, and an
 * object that differs is deleted from the target again and counted as failed.
 *
 * <p>A {@link Copy#sync sync} copy copies an object only when the target lacks it, holds another
 * size, or the source wrote it after {@code since}, and deletes from the target what the source no
 * longer has: the target then mirrors the source.
 *
 * <p>The trash of a repository type ({@code trash/<day>/<time>/<path>}) is copied by writing each
 * object at its original path and deleting it there, so the target's own delete puts it into the
 * target's trash, encrypted like everything else. The trash of a repository that no longer exists
 * is skipped: its keys are shredded once its trash window is over (RPS-2952).
 */
@Slf4j
public final class StorageMigrationCopyUtils {

  /** The root of the trash of a strategy, below its base path. */
  public static final String TRASH_ROOT = "trash/";

  /** The day and time directories of a trashed object before its original path. */
  private static final int TRASH_PREFIX_SEGMENTS = 3;

  private static final int MAX_ERROR_LENGTH = 512;
  private static final int BUFFER_SIZE = 64 * 1024;
  private static final Pattern UUID_SEGMENT =
      Pattern.compile(
          "\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}");

  private StorageMigrationCopyUtils() {}

  /** What a copy reports after each object it handled, to save its progress now and then. */
  @FunctionalInterface
  public interface ProgressListener {
    void onObject(Tally tally);
  }

  /**
   * One copy: from {@code source} to {@code target} (the target's encryption decorator), for the
   * repository {@code repoName}, from after the cursor of {@code tally} on.
   *
   * @param source the strategy of the current storage
   * @param target the encrypted strategy of the target
   * @param repoName the repository, for the strategies
   * @param sync whether this is a sync: copy only what changed, delete what is gone
   * @param since a sync copies again what the source wrote after this; null copies by size only
   * @param stopRequested asked before each object; the copy ends when it answers true
   * @param listener called after each object
   */
  public record Copy(
      StorageStrategy source,
      StorageStrategy target,
      String repoName,
      boolean sync,
      @Nullable Instant since,
      BooleanSupplier stopRequested,
      ProgressListener listener) {}

  /**
   * Copies the objects below {@code root}.
   *
   * @throws StorageUnavailableException when the source or the target cannot be reached: the copy
   *     stops there and goes on after the cursor later
   */
  public static void copyTree(final Copy copy, final StoragePath root, final Tally tally) {
    StorageTreeWalk.walk(
        root,
        directory -> listOrEmpty(copy.source(), directory),
        tally.getLastPath(),
        copy.stopRequested(),
        new TreeVisitor(copy, tally));
  }

  /**
   * Copies the trash of the strategy: each object is written at its original path in the target and
   * deleted there.
   *
   * @param repoExists whether a repository of the installation has this id
   */
  public static void copyTrash(
      final Copy copy, final Predicate<UUID> repoExists, final Tally tally) {
    StorageTreeWalk.walk(
        StoragePath.ofPath(TRASH_ROOT),
        directory -> listOrEmpty(copy.source(), directory),
        tally.getLastPath(),
        copy.stopRequested(),
        (path, item) -> {
          copyTrashedObject(copy, repoExists, path, tally);
          tally.setLastPath(path.getPath());
          copy.listener().onObject(tally);
        });
  }

  private static void copyTrashedObject(
      final Copy copy,
      final Predicate<UUID> repoExists,
      final StoragePath path,
      final Tally tally) {
    final var original = originalPathOf(path.getPath());

    if (original.isEmpty() || !repoExists.test(repoIdOf(original.get()))) {
      tally.skipped++;
      return;
    }

    if (copyObject(copy, path, original.get(), tally)) {
      copy.target().delete(original.get());
    }
  }

  /**
   * The path an object of the trash had before it was deleted: {@code trash/<day>/<time>/<path>},
   * with {@code <path>} below a repository ({@code <repoId>/...}) or a direct path that names one
   * ({@code sbom/<repoId>/...}).
   */
  public static Optional<StoragePath> originalPathOf(final String trashed) {
    final var segments = trashed.split("/", -1);

    if (segments.length <= TRASH_PREFIX_SEGMENTS + 1) {
      return Optional.empty();
    }

    final var first = segments[TRASH_PREFIX_SEGMENTS];
    final var rest =
        String.join("/", Arrays.copyOfRange(segments, TRASH_PREFIX_SEGMENTS + 1, segments.length));

    if (UUID_SEGMENT.matcher(first).matches()) {
      return Optional.of(StoragePath.of(UUID.fromString(first), rest));
    }

    return Arrays.stream(segments, TRASH_PREFIX_SEGMENTS, segments.length)
            .anyMatch(segment -> UUID_SEGMENT.matcher(segment).matches())
        ? Optional.of(StoragePath.ofPath(first + "/" + rest))
        : Optional.empty();
  }

  /** The repository the original path of a trashed object belongs to. */
  private static UUID repoIdOf(final StoragePath path) {
    final var storageKey = path.getStorageKey();

    if (storageKey != null) {
      return storageKey;
    }

    return Arrays.stream(path.getPath().split("/", -1))
        .filter(segment -> UUID_SEGMENT.matcher(segment).matches())
        .findFirst()
        .map(UUID::fromString)
        .orElseThrow();
  }

  /**
   * Copies the object at {@code from} in the source to {@code to} in the target and verifies it.
   *
   * @return whether it was copied and verified
   * @throws StorageUnavailableException when a storage cannot be reached
   */
  private static boolean copyObject(
      final Copy copy, final StoragePath from, final StoragePath to, final Tally tally) {
    try {
      final var stored = copy.source().get(from, copy.repoName());

      if (stored.isEmpty()) {
        // Deleted since it was listed.
        tally.skipped++;
        return false;
      }

      final var sha256 = sha256();
      final long bytes = write(copy, stored.get(), to, sha256);
      final var readBack = readBack(copy, to);

      // The digests compare what the target read; the length proves it read the whole object.
      if (bytes != stored.get().contentLength()
          || !MessageDigest.isEqual(sha256.digest(), readBack)) {
        copy.target().delete(to);
        tally.fail(to, "the SHA-256 of the copy differs from the source");
        return false;
      }

      tally.copied++;
      tally.copiedBytes += bytes;
      return true;
    } catch (final StorageUnavailableException e) {
      throw e;
    } catch (final IOException | RuntimeException e) {
      tally.fail(to, e.getMessage());
      return false;
    }
  }

  /** Writes the object through {@code sha256} and answers how many bytes the target took. */
  private static long write(
      final Copy copy, final Resource stored, final StoragePath to, final MessageDigest sha256)
      throws IOException {
    try (var in = new CountingInputStream(new DigestInputStream(stored.getInputStream(), sha256))) {
      copy.target().write(copy.repoName(), to, in);
      return in.count();
    }
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  private static byte[] readBack(final Copy copy, final StoragePath path) throws IOException {
    final var copied =
        copy.target()
            .get(path, copy.repoName())
            .orElseThrow(() -> new IOException("the copy is not in the target"));

    final var sha256 = sha256();

    try (var in = new DigestInputStream(copied.getInputStream(), sha256)) {
      in.transferTo(OutputStream.nullOutputStream());
    }

    return sha256.digest();
  }

  private static List<StorageItemInfo> listOrEmpty(
      final StorageStrategy strategy, final StoragePath directory) {
    try {
      return strategy.listDirectoryContents(directory);
    } catch (final ItemNotFoundException _) {
      return List.of();
    }
  }

  /** The walk of a tree: copies its files, and in a sync deletes what the source no longer has. */
  private static final class TreeVisitor implements StorageTreeWalk.Visitor {

    private final Copy copy;
    private final Tally tally;

    /** The target's entries of the directory being walked, by name, in a sync. */
    private Map<String, StorageItemInfo> targetEntries = Map.of();

    TreeVisitor(final Copy copy, final Tally tally) {
      this.copy = copy;
      this.tally = tally;
    }

    @Override
    public void directory(final StoragePath directory, final List<StorageItemInfo> entries) {
      if (!this.copy.sync()) {
        return;
      }

      final var inTarget = new HashMap<String, StorageItemInfo>();
      listOrEmpty(this.copy.target(), directory).forEach(item -> inTarget.put(nameOf(item), item));
      final var inSource = entries.stream().map(TreeVisitor::nameOf).collect(Collectors.toSet());
      this.targetEntries = Map.copyOf(inTarget);

      inTarget.entrySet().stream()
          .filter(entry -> !inSource.contains(entry.getKey()))
          .sorted(Map.Entry.comparingByKey())
          .forEach(entry -> this.deleteFromTarget(directory, entry.getValue()));
    }

    private void deleteFromTarget(final StoragePath directory, final StorageItemInfo item) {
      final var name = stripSlash(item.getName());

      if (name.isEmpty() || "..".equals(name)) {
        return;
      }

      this.copy.target().delete(StorageTreeWalk.child(directory, name, item.isDirectory()));
      this.tally.deleted++;
    }

    @Override
    public void file(final StoragePath path, final StorageItemInfo item) {
      if (this.isUnchanged(item)) {
        this.tally.unchanged++;
      } else {
        copyObject(this.copy, path, path, this.tally);
      }

      this.tally.setLastPath(path.getPath());
      this.copy.listener().onObject(this.tally);
    }

    /** Whether a sync finds the object in the target as the source has it. */
    private boolean isUnchanged(final StorageItemInfo item) {
      final var inTarget = this.copy.sync() ? this.targetEntries.get(nameOf(item)) : null;

      return inTarget != null
          && inTarget.getSize() != null
          && inTarget.getSize().equals(item.getSize())
          && !isWrittenAfter(item, this.copy.since());
    }

    private static boolean isWrittenAfter(
        final StorageItemInfo item, final @Nullable Instant since) {
      final var createdAt = item.getCreatedAt();

      return since == null || createdAt == null || createdAt.isAfter(since);
    }

    private static String nameOf(final StorageItemInfo item) {
      final var name = stripSlash(item.getName());
      return item.isDirectory() ? name + "/" : name;
    }

    private static String stripSlash(final String name) {
      return name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
    }
  }

  /** The counts of one part and its cursor, as the copy goes. */
  @Getter
  public static final class Tally {

    private @Nullable String lastPath;
    private long copied;
    private long copiedBytes;
    private long unchanged;
    private long deleted;
    private long skipped;
    private long failed;
    private @Nullable String error;

    public Tally(
        final @Nullable String lastPath,
        final long copied,
        final long copiedBytes,
        final long unchanged,
        final long deleted,
        final long skipped,
        final long failed) {
      this.lastPath = lastPath;
      this.copied = copied;
      this.copiedBytes = copiedBytes;
      this.unchanged = unchanged;
      this.deleted = deleted;
      this.skipped = skipped;
      this.failed = failed;
    }

    public void setLastPath(final String lastPath) {
      this.lastPath = lastPath;
    }

    public void setError(final String error) {
      this.error = truncate(error);
    }

    private void fail(final StoragePath path, final @Nullable String reason) {
      this.failed++;
      this.setError(path.getPath() + ": " + reason);
      log.warn("Storage migration: {} not copied: {}", path.getPath(), reason);
    }

    private static String truncate(final String text) {
      return text.length() <= MAX_ERROR_LENGTH ? text : text.substring(0, MAX_ERROR_LENGTH);
    }
  }

  /** Counts the bytes read. A skip reads the bytes instead, so a digest below sees every byte. */
  private static final class CountingInputStream extends FilterInputStream {

    private long count;

    CountingInputStream(final InputStream in) {
      super(in);
    }

    @Override
    public int read() throws IOException {
      final int b = super.read();

      if (b >= 0) {
        this.count++;
      }

      return b;
    }

    @Override
    public int read(final byte[] buffer, final int offset, final int length) throws IOException {
      final int n = super.read(buffer, offset, length);

      if (n > 0) {
        this.count += n;
      }

      return n;
    }

    @Override
    public long skip(final long n) throws IOException {
      final var buffer = new byte[(int) Math.min(n, BUFFER_SIZE)];
      final int read = this.read(buffer, 0, buffer.length);
      return Math.max(read, 0);
    }

    long count() {
      return this.count;
    }
  }
}
