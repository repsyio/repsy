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
import java.util.ArrayList;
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
    final var pending = new ArrayList<StoragePath>();
    pending.add(root);

    while (!pending.isEmpty() && !stopRequested.getAsBoolean()) {
      final var directory = pending.removeLast();
      final var entries = entriesOf(lister.list(directory));
      visitor.directory(directory, entries);
      final var subdirectories = visitEntries(directory, entries, after, stopRequested, visitor);

      // Depth first in path order: the first subdirectory is walked next.
      pending.addAll(subdirectories.reversed());
    }
  }

  /** Visits the files of one directory and answers its subdirectories still to walk. */
  private static List<StoragePath> visitEntries(
      final StoragePath directory,
      final List<StorageItemInfo> entries,
      final @Nullable String after,
      final BooleanSupplier stopRequested,
      final Visitor visitor) {
    final var subdirectories = new ArrayList<StoragePath>();

    for (int i = 0; i < entries.size() && !stopRequested.getAsBoolean(); i++) {
      final var item = entries.get(i);
      final var path = child(directory, stripSlash(item.getName()), item.isDirectory());

      if (!item.isDirectory()) {
        visitFile(path, item, after, visitor);
      } else if (isAfterOrHolds(path.getPath(), after)) {
        subdirectories.add(path);
      }
    }

    return subdirectories;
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

  private static List<StorageItemInfo> entriesOf(final List<StorageItemInfo> listed) {
    return listed.stream()
        .filter(item -> !isNavigationEntry(stripSlash(item.getName())))
        .sorted(PATH_ORDER)
        .toList();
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
