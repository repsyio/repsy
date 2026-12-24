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
package io.repsy.libs.storage.gateway.filesystem.services;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.APPEND;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.libs.storage.core.dtos.StaleFile;
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.dtos.TrashCleanupResult;
import io.repsy.libs.storage.core.exceptions.InvalidStoragePathException;
import io.repsy.libs.storage.core.exceptions.IsADirectoryException;
import io.repsy.libs.storage.core.exceptions.StorageUnavailableException;
import io.repsy.libs.storage.core.services.StorageStrategy;
import java.io.File;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import lombok.SneakyThrows;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.scheduling.annotation.Async;

public class FileSystemStorageStrategy implements StorageStrategy {

  private static final String PATH_DELIMITER = "/";
  private static final String NO_PARENT_DIRECTORY = "The storage path has no parent directory";

  /**
   * A {@link #write} streams into a hidden sibling named {@code .repsy-write-<uuid>.tmp} and moves
   * it over the target once the stream was read to its end. A file with such a name is never
   * listed, counted, served or accepted as a target.
   */
  private static final String TEMP_FILE_PREFIX = ".repsy-write-";

  private static final String TEMP_FILE_SUFFIX = ".tmp";

  /**
   * How long a temporary write file may go without being modified before {@link #clearTrash()}
   * treats it as left behind by a crashed JVM. A live write modifies its file all the time, so this
   * only has to outlast the longest stall of a client that is still uploading.
   */
  private static final Duration ORPHANED_TEMP_FILE_AGE = Duration.ofDays(1);

  private final Path basePath;
  private final Path trashPath;
  private final Duration trashRetentionPeriod;

  public FileSystemStorageStrategy(
      final String basePath, final String trashPath, final Duration trashRetentionPeriod) {
    this.basePath = Path.of(basePath);
    this.trashPath = Path.of(trashPath);
    this.trashRetentionPeriod = trashRetentionPeriod;
  }

  public FileSystemStorageStrategy(final String basePath, final String trashPath) {
    this.basePath = Path.of(basePath);
    this.trashPath = Path.of(trashPath);
    this.trashRetentionPeriod = Duration.ZERO;
  }

  @Override
  @SneakyThrows
  public Optional<Resource> get(final StoragePath storagePath, final String repoName)
      throws IsADirectoryException {
    final Path physicalPath = this.toPhysicalPath(storagePath);
    final UrlResource urlResource = new UrlResource(physicalPath.toUri());

    if (isTempFile(physicalPath) || !urlResource.exists()) {
      return Optional.empty();
    }

    final File file = urlResource.getFile();

    if (file.isDirectory()) {
      throw new IsADirectoryException();
    }

    return Optional.of(urlResource);
  }

  /**
   * Answers the files that were last written before {@code notModifiedSince}. A file removed while
   * the directory is walked (an upload finalized in the meantime) reads as a non-file and is left
   * out instead of failing the listing.
   */
  @Override
  @SneakyThrows
  public List<StaleFile> listStaleFiles(
      final StoragePath directory, final Instant notModifiedSince) {
    final Path path = this.toPhysicalPath(directory);

    if (!Files.isDirectory(path)) {
      return List.of();
    }

    final var staleFiles = new ArrayList<StaleFile>();

    try (final Stream<Path> stream = Files.list(path)) {
      for (final Path entry : (Iterable<Path>) stream::iterator) {
        final File file = entry.toFile();
        final long lastModified = file.lastModified();
        final long size = file.length();

        if (file.isFile()
            && !isTempFileName(file.getName())
            && Instant.ofEpochMilli(lastModified).isBefore(notModifiedSince)) {
          staleFiles.add(new StaleFile(file.getName(), size));
        }
      }
    }

    return staleFiles;
  }

  @Override
  @SneakyThrows
  public List<StorageItemInfo> listDirectoryContents(final StoragePath storagePath) {
    final Path folderPath = this.toPhysicalPath(storagePath);
    final File folder = folderPath.toFile();

    if (!folder.isDirectory()) {
      throw new ItemNotFoundException("resourceNotFound");
    }

    final List<StorageItemInfo> itemInfos = new ArrayList<>();
    final File[] files = folder.listFiles();

    if (files == null) {
      return itemInfos;
    }

    final Set<StorageItemInfo> directoryList = new TreeSet<>();
    final Set<StorageItemInfo> fileList = new TreeSet<>();

    this.addItems(files, directoryList, fileList);

    itemInfos.addAll(directoryList);
    itemInfos.addAll(fileList);

    return itemInfos;
  }

  /**
   * Lists the entries under {@code storagePath}, or the entries of a whole tree for a path inside a
   * repo. An entry that disappears while the tree is read is left out instead of failing the
   * listing: a concurrent write puts its bytes in a hidden temporary file that it then moves over
   * the target, so a listing that runs during a parallel deploy can meet a file that is gone a
   * moment later, and {@code Files.walk} answers that with an {@code UncheckedIOException}.
   */
  @SneakyThrows
  @Override
  public List<StorageItemInfo> listStorageItems(final StoragePath storagePath) {
    final Path path = this.toPhysicalPath(storagePath);

    final List<Path> entries = new ArrayList<>();

    if (storagePath.getStorageKey() == null) {
      try (final Stream<Path> stream = Files.list(path)) {
        stream.forEach(entries::add);
      }
    } else {
      walkTolerantly(path, entries);
    }

    return entries.stream()
        .filter(entry -> !isTempFile(entry))
        .map(this::toStorageItemInfoIfPresent)
        .flatMap(Optional::stream)
        .filter(si -> !si.getPath().equals(this.trashPath.toString()))
        .toList();
  }

  private static void walkTolerantly(final Path root, final List<Path> entries) throws IOException {

    Files.walkFileTree(
        root,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(
              final Path dir, final BasicFileAttributes attrs) {
            entries.add(dir);
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(final Path file, final BasicFileAttributes attrs) {
            entries.add(file);
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFileFailed(final Path file, final IOException exc)
              throws IOException {
            if (exc instanceof NoSuchFileException && !file.equals(root)) {
              return FileVisitResult.CONTINUE;
            }

            throw exc;
          }
        });
  }

  @SneakyThrows
  private Optional<StorageItemInfo> toStorageItemInfoIfPresent(final Path path) {
    try {
      return Optional.of(this.readStorageItemInfo(path));
    } catch (final NoSuchFileException _) {
      return Optional.empty();
    }
  }

  /**
   * The creation time to the millisecond, as the {@code java.util.Date} the listing used to carry
   * (RPS-2372): a listing's JSON and HTML show milliseconds, not the file system's finer ticks.
   */
  private static Instant creationInstant(final BasicFileAttributes attributes) {
    return Instant.ofEpochMilli(attributes.creationTime().toMillis());
  }

  private StorageItemInfo readStorageItemInfo(final Path path) throws IOException {
    final File file = path.toFile();

    final var fileAttributes = Files.readAttributes(file.toPath(), BasicFileAttributes.class);
    final Instant createdAt = creationInstant(fileAttributes);

    return StorageItemInfo.builder()
        .name(file.getName())
        .size(file.length())
        .createdAt(createdAt)
        .directory(file.isDirectory())
        .path(path.toString())
        .build();
  }

  /**
   * Writes the stream to the object, replacing what is there. The bytes go to a temporary file next
   * to the target first, and the file is moved over the target only after the stream was read to
   * its end, so a failure part-way (a dropped connection, a full disk) leaves the previous content
   * of the object byte-identical and removes the temporary file. A reader sees either the old or
   * the new content, never a part of it.
   *
   * <p>The move is atomic ({@link java.nio.file.StandardCopyOption#ATOMIC_MOVE}). A file system
   * that cannot do that gets a plain replacing move instead, which is not atomic but still only
   * runs after the full content was written. The permissions of the file that is replaced are kept
   * where the platform has them; a target that is a symbolic link is replaced by the new file
   * instead of being written through.
   *
   * <p>A JVM that dies during a write leaves its temporary file behind; {@link #clearTrash()}
   * removes such files once they are a day old. The usage change is the size of the new content
   * minus the size of the content it replaces.
   */
  @Override
  @SneakyThrows
  public BaseUsages write(
      final String repoName, final StoragePath storagePath, final InputStream inputStream) {
    long existingFileLength = 0;

    final Optional<Resource> existingFile = this.get(storagePath, repoName);

    if (existingFile.isPresent()) {
      existingFileLength = existingFile.get().contentLength();
    }

    final Path physicalPath = this.toPhysicalPath(storagePath);

    if (isTempFile(physicalPath)) {
      throw new InvalidStoragePathException("invalidStoragePath");
    }

    final Path directory = Objects.requireNonNull(physicalPath.getParent(), NO_PARENT_DIRECTORY);

    createDirectories(directory);

    final Path tempFile =
        directory.resolve(TEMP_FILE_PREFIX + UUID.randomUUID() + TEMP_FILE_SUFFIX);
    final long bytesWritten;

    try {
      try (final InputStream is = inputStream;
          final OutputStream os = openForWrite(tempFile, CREATE_NEW, WRITE)) {

        bytesWritten = is.transferTo(os);
      }

      keepPermissions(physicalPath, tempFile);
      storageStep(() -> moveIntoPlace(tempFile, physicalPath));
    } catch (final IOException | RuntimeException e) {
      deleteTempFile(tempFile, e);
      throw e;
    }

    return BaseUsages.builder().diskUsage(bytesWritten - existingFileLength).build();
  }

  /** A step of a write that touches the storage itself. */
  @FunctionalInterface
  private interface StorageWrite<T extends @Nullable Object> {
    T run() throws IOException;
  }

  /** A step of a write that touches the storage itself and answers nothing. */
  @FunctionalInterface
  private interface StorageWriteStep {
    void run() throws IOException;
  }

  /**
   * Runs a step that writes to the storage (creates a directory, opens a file for writing, moves a
   * file into place), turning its {@link IOException} into a {@link StorageUnavailableException}
   * (RPS-2104). Reads of the client's request body are not run through here: their failure is the
   * client's, not the storage's.
   */
  private static <T extends @Nullable Object> T storageWrite(final StorageWrite<T> step) {
    try {
      return step.run();
    } catch (final IOException e) {
      throw new StorageUnavailableException("The storage could not be written", e);
    }
  }

  private static void storageStep(final StorageWriteStep step) {
    storageWrite(
        () -> {
          step.run();
          return null;
        });
  }

  private static void createDirectories(final Path directory) {
    if (!Files.exists(directory)) {
      storageWrite(() -> Files.createDirectories(directory));
    }
  }

  /**
   * Opens the file for writing. A failure to open it, and every later failure to write, flush or
   * close it, is a {@link StorageUnavailableException}; an {@link IOException} that reaches the
   * caller of {@code transferTo} on it therefore comes from the input stream.
   */
  private static OutputStream openForWrite(final Path path, final StandardOpenOption... options) {
    return new StorageOutputStream(storageWrite(() -> Files.newOutputStream(path, options)));
  }

  /** An output stream whose {@link IOException}s are storage outages. */
  private static final class StorageOutputStream extends FilterOutputStream {

    StorageOutputStream(final OutputStream out) {
      super(out);
    }

    @Override
    public void write(final int b) {
      storageStep(() -> this.out.write(b));
    }

    @Override
    public void write(final byte[] b, final int off, final int len) {
      storageStep(() -> this.out.write(b, off, len));
    }

    @Override
    public void flush() {
      storageStep(this.out::flush);
    }

    @Override
    public void close() {
      storageStep(this.out::close);
    }
  }

  private static void moveIntoPlace(final Path tempFile, final Path target) throws IOException {
    try {
      Files.move(tempFile, target, ATOMIC_MOVE);
    } catch (final AtomicMoveNotSupportedException _) {
      Files.move(tempFile, target, REPLACE_EXISTING);
    }
  }

  /**
   * Gives the new file the permissions of the file it replaces, as an in-place write would have
   * kept them. Best effort: a file system without POSIX permissions, or a target that vanished in
   * the meantime, leaves the default permissions of a new file.
   */
  private static void keepPermissions(final Path target, final Path tempFile) {
    if (!Files.exists(target)) {
      return;
    }

    try {
      Files.setPosixFilePermissions(tempFile, Files.getPosixFilePermissions(target));
    } catch (final IOException | UnsupportedOperationException _) {
      // keep the default permissions of a new file
    }
  }

  private static void deleteTempFile(final Path tempFile, final Throwable cause) {
    try {
      Files.deleteIfExists(tempFile);
    } catch (final IOException e) {
      cause.addSuppressed(e);
    }
  }

  private static boolean isTempFile(final Path path) {
    final Path fileName = path.getFileName();
    return fileName != null && isTempFileName(fileName.toString());
  }

  private static boolean isTempFileName(final String name) {
    return name.startsWith(TEMP_FILE_PREFIX) && name.endsWith(TEMP_FILE_SUFFIX);
  }

  @Override
  @SneakyThrows
  public BaseUsages append(
      final String repoName, final StoragePath storagePath, final byte[] data) {

    final Path physicalPath = this.toPhysicalPath(storagePath);
    createDirectories(Objects.requireNonNull(physicalPath.getParent(), NO_PARENT_DIRECTORY));

    try (final var os = openForWrite(physicalPath, CREATE, APPEND)) {
      os.write(data);
    }

    return BaseUsages.builder().diskUsage(data.length).build();
  }

  @Override
  @SneakyThrows
  public BaseUsages appendStream(
      final String repoName, final StoragePath storagePath, final InputStream inputStream) {

    final Path physicalPath = this.toPhysicalPath(storagePath);
    createDirectories(Objects.requireNonNull(physicalPath.getParent(), NO_PARENT_DIRECTORY));

    final long lengthBefore = Files.exists(physicalPath) ? Files.size(physicalPath) : 0;
    final long bytesAppended;

    try (final InputStream is = inputStream;
        final OutputStream os = openForWrite(physicalPath, CREATE, APPEND)) {

      bytesAppended = is.transferTo(os);
    } catch (final IOException | RuntimeException e) {
      this.truncate(physicalPath, lengthBefore, e);
      throw e;
    }

    return BaseUsages.ofDisk(bytesAppended);
  }

  /** Cuts a partly appended file back to its length before the append. */
  private void truncate(final Path physicalPath, final long length, final Exception cause) {
    try {
      if (length == 0) {
        Files.deleteIfExists(physicalPath);
        return;
      }

      try (final FileChannel channel = FileChannel.open(physicalPath, StandardOpenOption.WRITE)) {
        channel.truncate(length);
      }
    } catch (final IOException e) {
      cause.addSuppressed(e);
    }
  }

  @Override
  public void createDirectory(final String name) throws IsADirectoryException {
    this.basePath.resolve(name).toFile().mkdirs();
  }

  private long calculatePathUsage(final StoragePath paths, final long size) {
    final File file = this.toPhysicalPath(paths).toFile();

    if (file.isFile()) {
      return file.length() + size;
    }

    long totalUsage = size;

    final File[] files = file.listFiles();

    if (files == null) {
      return totalUsage;
    }

    for (final File subFile : files) {
      if (isTempFileName(subFile.getName())) {
        continue;
      }

      final String subPath = paths.getRelativePath().getPath() + PATH_DELIMITER + subFile.getName();
      final UUID storageKey = paths.getStorageKey();
      final StoragePath storagePath =
          storageKey == null ? new StoragePath(subPath) : StoragePath.of(storageKey, subPath);
      totalUsage = this.calculatePathUsage(storagePath, totalUsage);
    }

    return totalUsage;
  }

  @Override
  public long calculatePathUsage(final StoragePath paths) {
    return this.calculatePathUsage(paths, 0L);
  }

  /**
   * Soft-deletes the file or directory at {@code storagePath}: it is moved into {@code
   * <trashPath>/<today>/<timestamp>/<path>}, so it stays recoverable until {@link #clearTrash()}
   * removes it for good after the retention period elapses. {@code Files.move} does not distinguish
   * a file from a directory, so a single object and a whole tree are soft-deleted the same way.
   *
   * <p>Idempotent: an object that is already gone (an earlier partial delete, a manual cleanup, a
   * database restored without its files, or a concurrent delete that got there first) counts as
   * deleted, so a caller that removes its rows next is not stuck behind a file that will never come
   * back. Only the absence of the object itself is tolerated: an object that exists but cannot be
   * moved still fails, so the caller can undo what it did before.
   */
  @SneakyThrows
  @Override
  public void delete(final StoragePath storagePath) {
    final Path basePathObj = this.toPhysicalPath(storagePath);
    final String relativePath =
        String.join(
            "/",
            LocalDate.now(ZoneId.systemDefault()).toString(),
            Instant.now().toString(),
            storagePath.getPath());
    final Path trashPathObj = this.trashPath.resolve(relativePath);

    if (Files.notExists(basePathObj, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }

    Files.createDirectories(trashPathObj.getParent());

    try {
      Files.move(basePathObj, trashPathObj);
    } catch (final NoSuchFileException e) {
      // The object vanished between the check and the move; anything else missing is a failure.
      if (Files.exists(basePathObj, LinkOption.NOFOLLOW_LINKS)) {
        throw e;
      }
    }
  }

  @Override
  public boolean canMoveAndErase() {
    return true;
  }

  /**
   * Moves the file, or the directory: renamed in one step when the target does not exist, else file
   * by file into it, replacing what is there, and the emptied source directories removed.
   */
  @SneakyThrows
  @Override
  public void move(final StoragePath source, final StoragePath target) {
    final Path from = this.toPhysicalPath(source);
    final Path to = this.toPhysicalPath(target);

    if (Files.notExists(from, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }

    Files.createDirectories(to.getParent());

    if (!Files.isDirectory(from) || Files.notExists(to)) {
      Files.move(from, to, REPLACE_EXISTING);
      return;
    }

    mergeInto(from, to);
  }

  private static void mergeInto(final Path from, final Path to) throws IOException {
    Files.walkFileTree(
        from,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(final Path dir, final BasicFileAttributes attrs)
              throws IOException {
            Files.createDirectories(to.resolve(from.relativize(dir)));
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(final Path file, final BasicFileAttributes attrs)
              throws IOException {
            Files.move(file, to.resolve(from.relativize(file)), REPLACE_EXISTING);
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult postVisitDirectory(final Path dir, final @Nullable IOException exc)
              throws IOException {
            if (exc != null) {
              throw exc;
            }
            Files.delete(dir);
            return FileVisitResult.CONTINUE;
          }
        });
  }

  /** Deletes the file, or the directory and everything below it, without the trash. */
  @SneakyThrows
  @Override
  public TrashCleanupResult erase(final StoragePath path) {
    final Path physical = this.toPhysicalPath(path);

    if (physical.equals(this.basePath.normalize())) {
      throw new InvalidStoragePathException("invalidStoragePath");
    }

    if (Files.notExists(physical, LinkOption.NOFOLLOW_LINKS)) {
      return TrashCleanupResult.EMPTY;
    }

    return deleteRecursivelyWithStats(physical);
  }

  /**
   * Deletes the date directories of the trash that are older than the retention period, for good.
   *
   * <p>{@link #delete} files a deleted item under the directory named after today's date in the
   * system time zone, and this method reads that name back in the same zone, so a directory counts
   * as old once its whole day lies before {@code now - retention}. A retention of at least one day
   * therefore never touches the directory a concurrent delete is moving into. A {@link
   * Duration#ZERO} retention does, and is only meant for tests. A directory whose name is not a
   * date is not ours and is left alone.
   *
   * <p>Runs on the application's {@code maintenanceTaskExecutor}: walking and deleting the trash
   * can take minutes and must not hold up the default {@code @Async} pool. An application that
   * enables {@code @Async} has to define a bean of that name. Spring executes this method on that
   * pool and reports an exception it throws through the returned future instead of throwing it
   * synchronously, because the return type is a future.
   */
  @SneakyThrows
  @Async("maintenanceTaskExecutor")
  @Override
  public CompletableFuture<TrashCleanupResult> clearTrash() {
    this.deleteOrphanedTempFiles();

    if (!Files.exists(this.trashPath) || !Files.isDirectory(this.trashPath)) {
      return CompletableFuture.completedFuture(TrashCleanupResult.EMPTY);
    }

    final Instant threshold = Instant.now().minus(this.trashRetentionPeriod);
    TrashCleanupResult result = TrashCleanupResult.EMPTY;

    try (final Stream<Path> trashItems = Files.list(this.trashPath)) {
      final List<Path> dateDirs = trashItems.filter(Files::isDirectory).toList();

      for (final Path dateDir : dateDirs) {
        final Optional<Instant> dirInstant = toDayStart(dateDir);

        if (dirInstant.isPresent() && dirInstant.get().isBefore(threshold)) {
          result = result.plus(deleteRecursivelyWithStats(dateDir));
        }
      }
    }

    return CompletableFuture.completedFuture(result);
  }

  /**
   * Deletes the temporary files of {@link #write} that a JVM died on: hidden write files under the
   * base path that have not been modified for a day. Best effort and not part of the trash result:
   * an entry that cannot be read or removed is skipped, and the trash directory is not entered.
   */
  @SneakyThrows
  private void deleteOrphanedTempFiles() {
    if (!Files.isDirectory(this.basePath)) {
      return;
    }

    final FileTime threshold = FileTime.from(Instant.now().minus(ORPHANED_TEMP_FILE_AGE));

    Files.walkFileTree(
        this.basePath,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(
              final Path dir, final BasicFileAttributes attrs) {
            return dir.normalize().equals(FileSystemStorageStrategy.this.trashPath.normalize())
                ? FileVisitResult.SKIP_SUBTREE
                : FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(final Path file, final BasicFileAttributes attrs) {
            if (isTempFile(file) && attrs.lastModifiedTime().compareTo(threshold) < 0) {
              try {
                Files.deleteIfExists(file);
              } catch (final IOException _) {
                // left for the next pass
              }
            }
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFileFailed(final Path file, final IOException exc) {
            return FileVisitResult.CONTINUE;
          }
        });
  }

  /**
   * Deletes {@code directory} and everything under it, for good, tallying what it removed along the
   * way. The stats are gathered while walking rather than beforehand, so they reflect exactly what
   * this call actually deleted.
   */
  @SneakyThrows
  private static TrashCleanupResult deleteRecursivelyWithStats(final Path directory) {
    final AtomicInteger directoriesDeleted = new AtomicInteger();
    final AtomicInteger filesDeleted = new AtomicInteger();
    final AtomicLong bytesFreed = new AtomicLong();

    Files.walkFileTree(
        directory,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult visitFile(final Path file, final BasicFileAttributes attrs)
              throws IOException {
            bytesFreed.addAndGet(attrs.size());
            filesDeleted.incrementAndGet();
            Files.delete(file);
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult postVisitDirectory(final Path dir, final @Nullable IOException exc)
              throws IOException {
            if (exc != null) {
              throw exc;
            }
            Files.delete(dir);
            directoriesDeleted.incrementAndGet();
            return FileVisitResult.CONTINUE;
          }
        });

    return new TrashCleanupResult(directoriesDeleted.get(), filesDeleted.get(), bytesFreed.get());
  }

  private static Optional<Instant> toDayStart(final Path dateDir) {
    try {
      return Optional.of(
          LocalDate.parse(dateDir.getFileName().toString())
              .atStartOfDay(ZoneId.systemDefault())
              .toInstant());
    } catch (final DateTimeParseException _) {
      return Optional.empty();
    }
  }

  @Override
  public BaseUsages getUsages(
      final StoragePath storagePath, final String repoName, final long contentLength)
      throws IOException {
    final Optional<Resource> file = this.get(storagePath, repoName);

    long existingFileLength = 0;

    if (file.isPresent()) {
      existingFileLength = file.get().contentLength();
    }

    return BaseUsages.builder().diskUsage(contentLength - existingFileLength).build();
  }

  @Override
  public long getFileUsage(final StoragePath storagePath, final String repoName)
      throws IOException {
    final Optional<Resource> file = this.get(storagePath, repoName);

    long existingFileLength = 0;

    if (file.isPresent()) {
      existingFileLength = file.get().contentLength();
    }

    return existingFileLength;
  }

  /**
   * Renames the object to its digest. The target is content-addressed, so when it already exists
   * (the same layer pushed twice, or concurrently) it holds the same bytes: the redundant source is
   * dropped and the call succeeds, answering the bytes it freed as negative disk usage. The digest
   * comes from the client, so it has to be a plain file name: anything that could leave the
   * source's directory is refused.
   */
  @SneakyThrows
  @Override
  public BaseUsages renameObject(final StoragePath storagePath, final String digest) {
    if (digest.isEmpty()
        || digest.equals(".")
        || digest.contains("..")
        || digest.contains("/")
        || digest.contains("\\")) {
      throw new InvalidStoragePathException("invalidStoragePath");
    }
    final Path basePathObj = this.toPhysicalPath(storagePath);
    return storageWrite(
        () -> this.moveOrDropDuplicate(basePathObj, basePathObj.resolveSibling(digest)));
  }

  private BaseUsages moveOrDropDuplicate(final Path source, final Path target) throws IOException {
    try {
      Files.move(source, target);
      return BaseUsages.ofDisk(0);
    } catch (final FileAlreadyExistsException _) {
      final var size = Files.size(source);
      Files.deleteIfExists(source);
      return BaseUsages.ofDisk(-size);
    }
  }

  private Path toPhysicalPath(final StoragePath storagePath) {
    final var normalized = this.basePath.normalize();
    final var resolved = normalized.resolve(storagePath.getPath()).normalize();
    if (!resolved.startsWith(normalized)) {
      throw new InvalidStoragePathException("invalidStoragePath");
    }
    return resolved;
  }

  private void addItems(
      final File[] files,
      final Set<StorageItemInfo> directoryList,
      final Set<StorageItemInfo> fileList)
      throws IOException {
    for (final File file : files) {
      final String fileName = file.getName();

      if (isTempFileName(fileName) || file.getPath().equals(this.trashPath.toString())) {
        continue;
      }

      final var fileAttributes = Files.readAttributes(file.toPath(), BasicFileAttributes.class);

      final StorageItemInfo itemInfo =
          StorageItemInfo.builder().createdAt(creationInstant(fileAttributes)).build();

      if (Files.isDirectory(file.toPath()) && !file.getPath().equals(this.trashPath.toString())) {
        itemInfo.setName(fileName + "/");
        itemInfo.setDirectory(true);
        directoryList.add(itemInfo);
      } else {
        itemInfo.setName(fileName);
        itemInfo.setDirectory(false);
        itemInfo.setSize(fileAttributes.size());
        fileList.add(itemInfo);
      }
    }
  }
}
