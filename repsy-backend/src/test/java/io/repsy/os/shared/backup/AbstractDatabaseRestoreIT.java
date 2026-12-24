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
package io.repsy.os.shared.backup;

import static org.assertj.core.api.Assertions.assertThat;

import io.repsy.os.RepsyApplication;
import io.repsy.os.server.protocols.maven.shared.storage.services.MavenStorageService;
import io.repsy.os.shared.backup.dtos.StoredBackup;
import io.repsy.os.shared.backup.services.DatabaseBackupService;
import io.repsy.os.shared.backup.services.DatabaseRestoreService;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.MinIOContainer;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Object;

/**
 * The acceptance test of RPS-2971: an installation that stores a Maven artifact and backs its
 * database up to S3 (MinIO) is lost, and a new, empty installation that gets only the master key,
 * the storage and the backup store restores the backup at its start and serves the artifact.
 *
 * <p>It starts the real application twice (a real Tomcat on free ports), once per installation, so
 * it extends no shared base: each installation needs a database of its own, and the restore runs
 * before Flyway, at the start of the context. The storage directory stands in for the Repsy Cloud
 * bucket of the artifacts, which outlives the machine, so both installations share it.
 */
abstract class AbstractDatabaseRestoreIT {

  /** The test-only master key of both installations, base64 of 32 bytes. */
  protected static final String MASTER_KEY = "QmFja3VwVGVzdEtleS0yOTcxLW9ubHktZm9yLWl0cyE=";

  private static final String MINIO_IMAGE =
      System.getProperty("minio.image", "cgr.dev/chainguard/minio:latest");
  private static final String BUCKET = "repsy-backup-it";
  private static final String ADMIN_PASSWORD = "BackupAdmin1!";
  private static final String REPO = "backup-releases";
  private static final String ARTIFACT_PATH = "com/example/backup-lib/1.0.0/backup-lib-1.0.0.jar";
  private static final String POM_PATH = "com/example/backup-lib/1.0.0/backup-lib-1.0.0.pom";
  private static final String JAR_CONTENT = "the-jar-of-RPS-2971";
  private static final String POM =
      """
      <project xmlns="http://maven.apache.org/POM/4.0.0">
        <modelVersion>4.0.0</modelVersion>
        <groupId>com.example</groupId>
        <artifactId>backup-lib</artifactId>
        <version>1.0.0</version>
      </project>
      """;

  private static final MinIOContainer MINIO =
      new MinIOContainer(
          DockerImageName.parse(MINIO_IMAGE).asCompatibleSubstituteFor("minio/minio"));
  private static S3Client s3;

  private final HttpClient http = HttpClient.newHttpClient();
  private final String prefix = "it-" + System.nanoTime() + "/backups/";

  @TempDir private Path storage;

  @BeforeAll
  static void startMinio() {
    MINIO.start();
    s3 =
        S3Client.builder()
            .forcePathStyle(true)
            .region(Region.US_EAST_1)
            .endpointOverride(URI.create(MINIO.getS3URL()))
            .credentialsProvider(
                StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(MINIO.getUserName(), MINIO.getPassword())))
            .build();
    s3.createBucket(request -> request.bucket(BUCKET));
  }

  @AfterAll
  static void stopMinio() {
    s3.close();
    MINIO.stop();
  }

  /** The database settings of the lost installation. */
  protected abstract Map<String, String> sourceDatabase();

  /** The database settings of the new installation: an empty database. */
  protected abstract Map<String, String> targetDatabase();

  /** The dialect the backups are named with. */
  protected abstract String dialect();

  /** What the context needs on top of its settings, such as a client runner of the test. */
  protected ApplicationContextInitializer<ConfigurableApplicationContext> initializer() {
    return context -> {};
  }

  @Test
  @DisplayName("a new installation restores the encrypted backup and serves the stored artifact")
  void restoresTheBackupIntoAnEmptyInstallation() throws Exception {
    final String backupName;

    try (var lost = this.start(this.sourceDatabase(), Map.of())) {
      this.createMavenRepo(lost);
      assertThat(this.put(lost, POM_PATH, POM)).isEqualTo(200);
      assertThat(this.put(lost, ARTIFACT_PATH, JAR_CONTENT)).isEqualTo(200);

      backupName = lost.getBean(DatabaseBackupService.class).backUp().name();
    }

    assertThat(backupName).endsWith("." + this.dialect() + ".rbk");
    this.assertStoredAsCiphertext(backupName);

    try (var restored =
        this.start(this.targetDatabase(), Map.of("repsy.backup.restore", "latest"))) {
      assertThat(restored.getBean(DatabaseRestoreService.class).restoredBackup())
          .hasValueSatisfying(backup -> assertThat(backup.name()).isEqualTo(backupName));

      final var jar = this.get(restored, ARTIFACT_PATH);
      assertThat(jar.statusCode()).isEqualTo(200);
      assertThat(jar.body()).isEqualTo(JAR_CONTENT);
      assertThat(this.get(restored, POM_PATH).body()).contains("<artifactId>backup-lib");
      assertThat(restored.getBean(DatabaseBackupService.class).list())
          .extracting(StoredBackup::name)
          .contains(backupName);
    }
  }

  /** The stored backup starts with its plaintext header and holds nothing else readable. */
  private void assertStoredAsCiphertext(final String backupName) {
    final List<S3Object> objects =
        s3.listObjectsV2(request -> request.bucket(BUCKET).prefix(this.prefix)).contents();
    assertThat(objects).isNotEmpty().allMatch(object -> object.key().startsWith(this.prefix));

    final var bytes =
        s3.getObject(
                request -> request.bucket(BUCKET).key(this.prefix + backupName),
                ResponseTransformer.toBytes())
            .asByteArray();
    final var text = new String(bytes, StandardCharsets.ISO_8859_1);

    assertThat(text).startsWith("RPSYDBK1");
    assertThat(text)
        .doesNotContain(REPO)
        .doesNotContain("backup-lib")
        .doesNotContain("flyway_schema_history")
        .doesNotContain("FLYWAY_SCHEMA_HISTORY")
        .doesNotContain("CREATE TABLE")
        .doesNotContain("PGDMP");
  }

  private ConfigurableApplicationContext start(
      final Map<String, String> database, final Map<String, String> extra) {
    final var settings = new LinkedHashMap<String, String>();
    settings.put("server.port", String.valueOf(freePort()));
    settings.put("multiport.ports.api", String.valueOf(freePort()));
    settings.put("storage-gateway.fs.base-path", this.storage.toString());
    settings.put("admin.initial-password", ADMIN_PASSWORD);
    settings.put("repsy.storage.encryption.enabled", "true");
    settings.put("repsy.crypto.keys.storage", MASTER_KEY);
    settings.put("repsy.backup.enabled", "true");
    settings.put("repsy.backup.key-check-initial-delay", "PT24H");
    settings.put("repsy.backup.s3.endpoint", MINIO.getS3URL());
    settings.put("repsy.backup.s3.region", "us-east-1");
    settings.put("repsy.backup.s3.bucket", BUCKET);
    settings.put("repsy.backup.s3.prefix", this.prefix);
    settings.put("repsy.backup.s3.access-key", MINIO.getUserName());
    settings.put("repsy.backup.s3.secret-key", MINIO.getPassword());
    settings.put("repsy.backup.s3.path-style", "true");
    settings.putAll(database);
    settings.putAll(extra);

    final var args = new ArrayList<String>();
    settings.forEach((key, value) -> args.add("--" + key + "=" + value));

    return new SpringApplicationBuilder(RepsyApplication.class)
        .initializers(this.initializer())
        .run(args.toArray(String[]::new));
  }

  private void createMavenRepo(final ConfigurableApplicationContext context) {
    final var repo =
        context.getBean(RepoTxService.class).createRepo(REPO, RepoType.MAVEN, true, null);
    context.getBean(MavenStorageService.class).createRepo(repo.getId());
  }

  private int put(
      final ConfigurableApplicationContext context, final String path, final String body)
      throws IOException, InterruptedException {
    final var request =
        HttpRequest.newBuilder(this.uri(context, path))
            .header("Authorization", basicAuth())
            .PUT(HttpRequest.BodyPublishers.ofString(body))
            .build();
    return this.http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
  }

  private HttpResponse<String> get(final ConfigurableApplicationContext context, final String path)
      throws IOException, InterruptedException {
    final var request =
        HttpRequest.newBuilder(this.uri(context, path))
            .header("Authorization", basicAuth())
            .GET()
            .build();
    return this.http.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private URI uri(final ConfigurableApplicationContext context, final String path) {
    final var port = context.getEnvironment().getRequiredProperty("server.port");
    return URI.create("http://localhost:" + port + "/" + REPO + "/" + path);
  }

  private static String basicAuth() {
    final var raw = ("admin:" + ADMIN_PASSWORD).getBytes(StandardCharsets.UTF_8);
    return "Basic " + Base64.getEncoder().encodeToString(raw);
  }

  private static int freePort() {
    try (var socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
