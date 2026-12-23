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

import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/**
 * Walks the files of a storage tree one directory listing at a time, in path order: the entries of
 * a directory sorted by name, a directory as its name followed by {@code /}. That order is the
 * order of the full paths as strings, so a walk can be taken up after the last path it handled (its
 * cursor) without keeping anything else: every path up to the cursor is skipped, and a directory
 * whose whole subtree sorts before the cursor is not listed at all.
 *
 * <p>The rekey of a repository moves its objects with it (RPS-2952) and the migration of an
 * installation to encrypted storage copies them with it (RPS-2970).
 */
public final class StorageTreeWalk {

  private static final Comparator<StorageItemInfo> PATH_ORDER =
      Comparator.comparing(StorageTreeWalk::sortKey);

  private StorageTreeWalk() {}

  /** Lists the entries of one directory: empty when there is no such directory. */
  @FunctionalInterface
  public interface Lister {
    List<StorageItemInfo> list(StoragePath directory);
  }

  /** What a walk does with the tree. */
  public interface Visitor {

    /**
     * Called with the entries of each directory the walk lists, before any of them is visited. The
     * entries are sorted, without the navigation entries.
     */
    default void directory(final StoragePath directory, final List<StorageItemInfo> entries) {
      // Most walks only look at the files.
    }

    /** Called with each file after the cursor, in path order. */
    void file(StoragePath path, StorageItemInfo item);
  }

  /**
   * Walks the files below {@code root}.
   *
   * @param root the directory to walk
   * @param lister lists one directory
   * @param after the cursor: the path of the last file handled, whose files up to it are skipped;
   *     null to walk the whole tree
   * @param stopRequested asked before each entry; the walk ends when it answers true
   * @param visitor called with each directory listed and each file after the cursor
   */
  public static void walk(
      final StoragePath root,
      final Lister lister,
      final @Nullable String after,
      final BooleanSupplier stopRequested,
      final Visitor visitor) {
    final var open = new ArrayDeque<Listing>();
    open.push(Listing.of(root, lister, visitor));

    while (!open.isEmpty() && !stopRequested.getAsBoolean()) {
      final var listing = open.peek();

      if (!listing.hasNext()) {
        open.pop();
        continue;
      }

      final var item = listing.next();
      final var path = child(listing.directory, stripSlash(item.getName()), item.isDirectory());

      if (!item.isDirectory()) {
        visitFile(path, item, after, visitor);
      } else if (isAfterOrHolds(path.getPath(), after)) {
        // Depth first: the subdirectory is walked before the entries after it.
        open.push(Listing.of(path, lister, visitor));
      }
    }
  }

  /** A directory being walked: its sorted entries and how far the walk got. */
  private static final class Listing {

    private final StoragePath directory;
    private final List<StorageItemInfo> entries;
    private int next;

    private Listing(final StoragePath directory, final List<StorageItemInfo> entries) {
      this.directory = directory;
      this.entries = entries;
    }

    static Listing of(final StoragePath directory, final Lister lister, final Visitor visitor) {
      final var entries = entriesOf(lister.list(directory));
      visitor.directory(directory, entries);
      return new Listing(directory, entries);
    }

    private static List<StorageItemInfo> entriesOf(final List<StorageItemInfo> listed) {
      return listed.stream()
          .filter(item -> !isNavigationEntry(stripSlash(item.getName())))
          .sorted(PATH_ORDER)
          .toList();
    }

    boolean hasNext() {
      return this.next < this.entries.size();
    }

    StorageItemInfo next() {
      return this.entries.get(this.next++);
    }
  }

  private static void visitFile(
      final StoragePath path,
      final StorageItemInfo item,
      final @Nullable String after,
      final Visitor visitor) {
    if (after == null || path.getPath().compareTo(after) > 0) {
      visitor.file(path, item);
    }
  }

  /** Whether some file below {@code directory} sorts after the cursor. */
  private static boolean isAfterOrHolds(final String directory, final @Nullable String after) {
    return after == null || after.startsWith(directory) || directory.compareTo(after) > 0;
  }

  private static String sortKey(final StorageItemInfo item) {
    final var name = stripSlash(item.getName());
    return item.isDirectory() ? name + "/" : name;
  }

  static boolean isNavigationEntry(final String name) {
    return name.isEmpty() || ".".equals(name) || "..".equals(name);
  }

  static String stripSlash(final String name) {
    return name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
  }

  /** The path of {@code name} in the directory {@code directory}. */
  public static StoragePath child(
      final StoragePath directory, final String name, final boolean isDirectory) {
    final var suffix = isDirectory ? "/" : "";
    final UUID storageKey = directory.getStorageKey();

    if (storageKey == null) {
      return StoragePath.ofPath(withSlash(directory.getPath()) + name + suffix);
    }

    return StoragePath.of(
        storageKey, withSlash(directory.getRelativePath().getPath()) + name + suffix);
  }

  private static String withSlash(final String path) {
    return path.isEmpty() || path.endsWith("/") ? path : path + "/";
  }
}
