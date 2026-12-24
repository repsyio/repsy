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
package io.repsy.os.shared.storage;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.libs.storage.core.dtos.StaleFile;
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.dtos.TrashCleanupResult;
import io.repsy.libs.storage.core.exceptions.IsADirectoryException;
import io.repsy.libs.storage.core.services.StorageStrategy;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Object;

/**
 * RPS-2970: a small S3 storage of one repository type in a bucket under a prefix, for {@link
 * StorageMigrationIT}. It stands in for the {@code repsy-cloud} storage plugin of repsy-mono, which
 * this repository does not build: it stores, reads, lists and soft-deletes (into {@code trash/},
 * like the file system storage) and leaves out what the migration and the reads after the switch do
 * not use.
 */
final class MinioStorageStrategy implements StorageStrategy {

  private static final String TRASH = "trash/";

  private final S3Client s3;
  private final String bucket;
  private final String prefix;
  private final Runnable afterWrite;

  /** {@code afterWrite} runs after each stored object: the IT stops a migration with it. */
  MinioStorageStrategy(
      final S3Client s3, final String bucket, final String prefix, final Runnable afterWrite) {
    this.s3 = s3;
    this.bucket = bucket;
    this.prefix = prefix.endsWith("/") ? prefix : prefix + "/";
    this.afterWrite = afterWrite;
  }

  private String key(final StoragePath path) {
    return this.prefix + strip(path.getPath());
  }

  private static String strip(final String path) {
    return path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
  }

  /** The prefix of the entries below {@code path}: the bucket prefix for the root. */
  private String directoryPrefix(final StoragePath path) {
    final var name = strip(path.getPath());

    return name.isEmpty() ? this.prefix : this.prefix + name + "/";
  }

  private List<S3Object> objectsBelow(final String below) {
    return this.s3
        .listObjectsV2Paginator(request -> request.bucket(this.bucket).prefix(below))
        .contents()
        .stream()
        .toList();
  }

  @Override
  public void createDirectory(final String name) {
    // S3 has no directories: a key's prefix is enough.
  }

  @Override
  public void delete(final StoragePath storagePath) {
    final var key = this.key(storagePath);
    final var trash =
        this.prefix
            + TRASH
            + LocalDate.now(ZoneId.systemDefault())
            + "/"
            + Instant.now()
            + "/"
            + strip(storagePath.getPath());

    if (this.exists(key)) {
      this.move(key, trash);
      return;
    }

    for (final var object : this.objectsBelow(key + "/")) {
      this.move(object.key(), trash + object.key().substring(key.length()));
    }
  }

  private void move(final String from, final String to) {
    this.s3.copyObject(
        request ->
            request
                .sourceBucket(this.bucket)
                .sourceKey(from)
                .destinationBucket(this.bucket)
                .destinationKey(to));
    this.s3.deleteObject(request -> request.bucket(this.bucket).key(from));
  }

  private boolean exists(final String key) {
    try {
      this.s3.headObject(request -> request.bucket(this.bucket).key(key));
      return true;
    } catch (final NoSuchKeyException _) {
      return false;
    }
  }

  @Override
  public CompletableFuture<TrashCleanupResult> clearTrash() {
    throw new UnsupportedOperationException("clearTrash");
  }

  @Override
  public long calculatePathUsage(final StoragePath paths) {
    return this.objectsBelow(this.directoryPrefix(paths)).stream().mapToLong(S3Object::size).sum();
  }

  @Override
  public long getFileUsage(final StoragePath storagePath, final String repoName)
      throws IOException {
    final var resource = this.get(storagePath, repoName);

    return resource.isPresent() ? resource.get().contentLength() : 0;
  }

  @Override
  public BaseUsages renameObject(final StoragePath storagePath, final String digest) {
    throw new UnsupportedOperationException("renameObject");
  }

  @Override
  public BaseUsages write(
      final String repoName, final StoragePath storagePath, final InputStream inputStream) {
    try (inputStream) {
      final var bytes = inputStream.readAllBytes();
      this.s3.putObject(
          request -> request.bucket(this.bucket).key(this.key(storagePath)),
          RequestBody.fromBytes(bytes));
      this.afterWrite.run();

      return BaseUsages.ofDisk(bytes.length);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Override
  public BaseUsages append(final String repoName, final StoragePath path, final byte[] data) {
    throw new UnsupportedOperationException("append");
  }

  @Override
  public BaseUsages appendStream(
      final String repoName, final StoragePath storagePath, final InputStream inputStream) {
    throw new UnsupportedOperationException("appendStream");
  }

  @Override
  public List<StaleFile> listStaleFiles(
      final StoragePath directory, final Instant notModifiedSince) {
    return List.of();
  }

  @Override
  public Optional<Resource> get(final StoragePath path, final String repoName)
      throws IsADirectoryException {
    final var key = this.key(path);

    try {
      final var bytes =
          this.s3.getObjectAsBytes(request -> request.bucket(this.bucket).key(key)).asByteArray();

      return Optional.of(new ByteArrayResource(bytes));
    } catch (final NoSuchKeyException _) {
      if (!this.objectsBelow(key + "/").isEmpty()) {
        throw new IsADirectoryException();
      }

      return Optional.empty();
    }
  }

  @Override
  public List<StorageItemInfo> listDirectoryContents(final StoragePath storagePath) {
    final var below = this.directoryPrefix(storagePath);
    final var pages =
        this.s3.listObjectsV2Paginator(
            request -> request.bucket(this.bucket).prefix(below).delimiter("/"));
    final var directories = new ArrayList<StorageItemInfo>();
    final var files = new ArrayList<StorageItemInfo>();

    for (final var page : pages) {
      for (final var common : page.commonPrefixes()) {
        final var name = common.prefix().substring(below.length());

        if (!(below.equals(this.prefix) && TRASH.equals(name))) {
          directories.add(
              StorageItemInfo.builder()
                  .name(name)
                  .directory(true)
                  .createdAt(Instant.EPOCH)
                  .build());
        }
      }

      for (final var object : page.contents()) {
        files.add(
            StorageItemInfo.builder()
                .name(object.key().substring(below.length()))
                .size(object.size())
                .createdAt(object.lastModified())
                .build());
      }
    }

    if (directories.isEmpty() && files.isEmpty() && !below.equals(this.prefix)) {
      throw new ItemNotFoundException("resourceNotFound");
    }

    final var items = new ArrayList<StorageItemInfo>(directories);
    items.addAll(files);

    return items;
  }

  @Override
  public List<StorageItemInfo> listStorageItems(final StoragePath storagePath) {
    return this.objectsBelow(this.directoryPrefix(storagePath)).stream()
        .map(
            object ->
                StorageItemInfo.builder()
                    .name(object.key().substring(object.key().lastIndexOf('/') + 1))
                    .path(object.key().substring(this.prefix.length()))
                    .size(object.size())
                    .createdAt(object.lastModified())
                    .build())
        .toList();
  }

  @Override
  public BaseUsages getUsages(
      final StoragePath storagePath, final String repoName, final long contentLength)
      throws IOException {
    return BaseUsages.ofDisk(contentLength - this.getFileUsage(storagePath, repoName));
  }
}
