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
package io.repsy.os.shared.backup.stores;

import io.repsy.libs.storage.core.contracts.BackupStore;
import io.repsy.libs.storage.core.dtos.BackupObject;
import io.repsy.os.shared.backup.configs.BackupProperties;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import org.jspecify.annotations.Nullable;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Object;

/**
 * Keeps the backups in an S3 compatible bucket, under a prefix ({@code REPSY_BACKUP_S3_*},
 * RPS-2971). Every call goes to the bucket; nothing is cached.
 */
public class S3BackupStore implements BackupStore, AutoCloseable {

  private static final String DEFAULT_REGION = "us-east-1";

  private final S3Client client;
  private final String bucket;
  private final String prefix;

  public S3BackupStore(final S3Client client, final String bucket, final String prefix) {
    this.client = client;
    this.bucket = bucket;
    this.prefix = prefix.isEmpty() || prefix.endsWith("/") ? prefix : prefix + "/";
  }

  /** The store of the {@code repsy.backup.s3} settings, whose bucket is set. */
  public static S3BackupStore of(final BackupProperties.S3 settings) {
    final var builder =
        S3Client.builder()
            .region(Region.of(orDefault(settings.region(), DEFAULT_REGION)))
            .credentialsProvider(credentialsOf(settings))
            .forcePathStyle(settings.pathStyle());
    final var endpoint = settings.endpoint();

    if (endpoint != null && !endpoint.isBlank()) {
      builder.endpointOverride(URI.create(endpoint));
    }

    return new S3BackupStore(builder.build(), orDefault(settings.bucket(), ""), settings.prefix());
  }

  @Override
  public String describe() {
    return "S3 bucket " + this.bucket + ", prefix " + this.prefix;
  }

  @Override
  public void write(final String name, final Path file) throws IOException {
    this.call(
        () ->
            this.client.putObject(
                request -> request.bucket(this.bucket).key(this.prefix + name),
                RequestBody.fromFile(file)));
  }

  @Override
  public List<BackupObject> list() throws IOException {
    return this.call(
        () ->
            this.client
                .listObjectsV2Paginator(request -> request.bucket(this.bucket).prefix(this.prefix))
                .contents()
                .stream()
                .map(this::toObject)
                .toList());
  }

  @Override
  public InputStream read(final String name) throws IOException {
    return this.call(
        () ->
            this.client.getObject(request -> request.bucket(this.bucket).key(this.prefix + name)));
  }

  @Override
  public void delete(final String name) throws IOException {
    this.call(
        () ->
            this.client.deleteObject(
                request -> request.bucket(this.bucket).key(this.prefix + name)));
  }

  @Override
  public void close() {
    this.client.close();
  }

  private BackupObject toObject(final S3Object object) {
    return new BackupObject(
        object.key().substring(this.prefix.length()), object.size(), object.lastModified());
  }

  private <T> T call(final S3Call<T> action) throws IOException {
    try {
      return action.run();
    } catch (final SdkException e) {
      throw new IOException("S3 " + this.describe() + ": " + e.getMessage(), e);
    }
  }

  private static AwsCredentialsProvider credentialsOf(final BackupProperties.S3 settings) {
    final var accessKey = settings.accessKey();
    final var secretKey = settings.secretKey();

    if (accessKey == null || accessKey.isBlank() || secretKey == null) {
      return DefaultCredentialsProvider.builder().build();
    }

    return StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey));
  }

  private static String orDefault(final @Nullable String value, final String fallback) {
    return value == null || value.isBlank() ? fallback : value;
  }

  @FunctionalInterface
  private interface S3Call<T> {
    T run();
  }
}
