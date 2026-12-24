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

import static io.repsy.os.server.protocols.helm.HelmChartFixtures.UPLOAD_PATH;
import static io.repsy.os.server.protocols.helm.HelmChartFixtures.chart;
import static io.repsy.os.server.protocols.ruby.RubyGemFixtures.PUBLISH_PATH;
import static io.repsy.os.server.protocols.ruby.RubyGemFixtures.gem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.os.generated.model.StorageMigrationInfo;
import io.repsy.os.generated.model.StorageMigrationMode;
import io.repsy.os.generated.model.StorageMigrationRun;
import io.repsy.os.generated.model.StorageMigrationState;
import io.repsy.os.server.protocols.npm.protocol.NpmPublishBodies;
import io.repsy.os.server.protocols.shared.AbstractRetentionSourceIT;
import io.repsy.os.server.protocols.shared.storage.FileSystemStorageBeanRegistrar;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.storage.configs.StorageEncryptionProperties;
import io.repsy.os.shared.storage.configs.StorageMigrationProperties;
import io.repsy.os.shared.storage.keys.RepoKeyProvider;
import io.repsy.os.shared.storage.services.StorageMasterKeyService;
import io.repsy.os.shared.storage.services.StorageMigrationService;
import io.repsy.os.shared.storage.services.StorageMigrationTxService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.storage.StorageMigrationTarget;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.MinIOContainer;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import tools.jackson.databind.ObjectMapper;

/**
 * RPS-2970: an installation on the file system migrates to encrypted S3 storage (MinIO in place of
 * the {@code repsy-cloud} plugin). One artifact of every format is published, the migration is cut
 * off after a few objects as a restart would, and a new service instance takes it up and completes
 * it with matching checksums, the trash included. A later run is a sync. After the switch, which
 * the test makes by routing the storage beans to the encrypted target, every protocol reads what it
 * published.
 *
 * <p>The migration runs on the test thread: the services under test are built with an executor that
 * runs the task at once. A publish commits (no test transaction), so the test deletes the migration
 * runs and the storage keys it made.
 */
@DisplayName("Migration to encrypted storage")
@TestPropertySource(properties = "repsy.storage.migration.target=" + StorageMigrationIT.TARGET)
@Import(StorageMigrationIT.MinioTargetConfig.class)
class StorageMigrationIT extends AbstractRetentionSourceIT {

  static final String TARGET = "repsy-cloud";

  private static final String BUCKET = "repsy-migration";
  private static final int WRITES_BEFORE_STOP = 5;
  private static final String IMAGE =
      System.getProperty("minio.image", "cgr.dev/chainguard/minio:latest");
  private static final MinIOContainer MINIO =
      new MinIOContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("minio/minio"));
  private static final S3Client S3;

  /** Where the storage beans read and write: the file system until the switch. */
  private static final AtomicReference<Map<RepoType, StorageStrategy>> SWITCHED =
      new AtomicReference<>(Map.of());

  /** Runs after every object the target stores. */
  private static final AtomicReference<Runnable> AFTER_WRITE = new AtomicReference<>(() -> {});

  static {
    MINIO.start();
    S3 =
        S3Client.builder()
            .forcePathStyle(true)
            .region(Region.US_EAST_1)
            .endpointOverride(URI.create(MINIO.getS3URL()))
            .credentialsProvider(
                StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(MINIO.getUserName(), MINIO.getPassword())))
            .build();
    S3.createBucket(request -> request.bucket(BUCKET));
  }

  @Autowired private StorageMigrationTxService migrationTxService;
  @Autowired private StorageMasterKeyService storageMasterKeyService;
  @Autowired private RepoTxService repoTxService;
  @Autowired private StorageStrategyRegistry registry;
  @Autowired private ObjectProvider<RepoKeyProvider> repoKeyProviders;
  @Autowired private ObjectProvider<StorageMigrationTarget> targets;
  @Autowired private StorageMigrationTarget target;
  @Autowired private StorageMigrationProperties migrationProperties;
  @Autowired private StorageEncryptionProperties encryptionProperties;
  @Autowired private ObjectMapper objectMapper;

  private final List<Published> published = new ArrayList<>();
  private Instant startedAt;

  /** The file one format publishes, and the protocol route that reads it. */
  private record Published(String name, MockHttpServletRequestBuilder read, byte[] bytes) {}

  /** Routes the {@code osStorageStrategy*} beans to the switched storage once it is set. */
  @TestConfiguration
  static class MinioTargetConfig {

    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    static BeanPostProcessor switchableStorage() {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessAfterInitialization(final Object bean, final String name) {
          for (final var type : RepoType.values()) {
            if (FileSystemStorageBeanRegistrar.beanName(type).equals(name)) {
              return switchable(type, (StorageStrategy) bean);
            }
          }

          return bean;
        }
      };
    }

    @Bean
    StorageMigrationTarget minioMigrationTarget() {
      final var strategies = new EnumMap<RepoType, StorageStrategy>(RepoType.class);

      for (final var type : RepoType.values()) {
        strategies.put(
            type,
            new MinioStorageStrategy(
                S3, BUCKET, type.name().toLowerCase(Locale.ROOT), () -> AFTER_WRITE.get().run()));
      }

      final var minio = new StorageStrategyRegistry(strategies);

      return new StorageMigrationTarget() {
        @Override
        public String backend() {
          return TARGET;
        }

        @Override
        public StorageStrategyRegistry registry() {
          return minio;
        }
      };
    }

    private static StorageStrategy switchable(final RepoType type, final StorageStrategy source) {
      return (StorageStrategy)
          Proxy.newProxyInstance(
              StorageStrategy.class.getClassLoader(),
              new Class<?>[] {StorageStrategy.class},
              (proxy, method, args) -> {
                final var current = SWITCHED.get().getOrDefault(type, source);

                try {
                  return method.invoke(current, args);
                } catch (final InvocationTargetException e) {
                  throw e.getCause();
                }
              });
    }
  }

  @BeforeEach
  void markStart() {
    this.startedAt = Instant.now();
  }

  @AfterEach
  void restoreStorage() {
    SWITCHED.set(Map.of());
    AFTER_WRITE.set(() -> {});
    this.jdbcTemplate.update(
        "delete from storage_migration where started_at >= ?", Timestamp.from(this.startedAt));
    this.jdbcTemplate.update(
        "delete from repo_storage_key where created_at >= ?", Timestamp.from(this.startedAt));
  }

  private StorageMigrationService service() {
    return new StorageMigrationService(
        this.migrationTxService,
        this.storageMasterKeyService,
        this.repoTxService,
        this.registry,
        this.repoKeyProviders,
        this.targets,
        this.migrationProperties,
        this.encryptionProperties,
        "file-system",
        EncryptedStorageStrategy.DEFAULT_TRASH_RETENTION,
        Runnable::run);
  }

  private Map<RepoType, StorageStrategy> encryptedTarget() {
    final var keys = this.repoKeyProviders.getObject();
    final var strategies = new EnumMap<RepoType, StorageStrategy>(RepoType.class);

    this.target
        .registry()
        .asMap()
        .forEach(
            (type, strategy) -> strategies.put(type, new EncryptedStorageStrategy(strategy, keys)));

    return strategies;
  }

  @Test
  @DisplayName("an interrupted migration completes on restart and every protocol reads after it")
  void migratesEveryFormatAcrossAnInterruption() throws Exception {
    this.publishEveryFormat();
    final var maven =
        this.repoRepository.findByName(this.published.getFirst().name()).orElseThrow();
    this.trash(maven, "trashed/notes.txt");

    final var first = this.service();
    final var writes = new AtomicInteger();
    AFTER_WRITE.set(
        () -> {
          if (writes.incrementAndGet() == WRITES_BEFORE_STOP) {
            first.destroy();
          }
        });
    final var interrupted = run(first.runNow());

    assertThat(interrupted.getMode()).isEqualTo(StorageMigrationMode.FULL);
    assertThat(interrupted.getState()).isEqualTo(StorageMigrationState.RUNNING);
    assertThat(interrupted.getCopiedObjects()).isEqualTo(WRITES_BEFORE_STOP);

    AFTER_WRITE.set(() -> {});
    final var restarted = this.service();
    restarted.resumeInterrupted();
    final var completed = run(restarted.getInfo());

    assertThat(completed.getId()).isEqualTo(interrupted.getId());
    assertThat(completed.getState()).isEqualTo(StorageMigrationState.COMPLETED);
    assertThat(completed.getFailedObjects()).isZero();
    assertThat(completed.getCopiedObjects()).isGreaterThan(WRITES_BEFORE_STOP);
    assertThat(completed.getCopiedBytes()).isPositive();
    this.assertChecksumsMatch();
    assertThat(
            S3.listObjectsV2(request -> request.bucket(BUCKET).prefix("maven/trash/")).contents())
        .isNotEmpty();

    this.write(maven, "late/added.txt");
    final var sync = run(restarted.runNow());

    assertThat(sync.getMode()).isEqualTo(StorageMigrationMode.SYNC);
    assertThat(sync.getState()).isEqualTo(StorageMigrationState.COMPLETED);
    assertThat(sync.getCopiedObjects()).isEqualTo(1);
    assertThat(sync.getUnchangedObjects()).isPositive();

    SWITCHED.set(this.encryptedTarget());

    for (final var file : this.published) {
      final var body =
          this.mockMvc
              .perform(file.read().header(AUTHORIZATION, this.protocolToken).with(protocolPort()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsByteArray();

      assertThat(body).as(file.name()).isEqualTo(file.bytes());
    }
  }

  private static StorageMigrationRun run(final StorageMigrationInfo info) {
    assertThat(info.getMigration()).isNotNull();

    return info.getMigration();
  }

  /** Every file of the published repositories reads the same from the encrypted target. */
  private void assertChecksumsMatch() throws IOException {
    final var encrypted = this.encryptedTarget();

    for (final var file : this.published) {
      final var repo = this.repoRepository.findByName(file.name()).orElseThrow();
      final var source = this.registry.get(repo.getType());
      final var items =
          source.listStorageItems(StoragePath.of(repo.getId())).stream()
              .filter(item -> !item.isDirectory())
              .toList();

      assertThat(items).as(file.name()).isNotEmpty();

      for (final var item : items) {
        // The file system lists physical paths: the object is what follows the repo's directory.
        final var physical = item.getPath();
        final var id = repo.getId().toString();
        final var path =
            StoragePath.of(
                repo.getId(), physical.substring(physical.indexOf(id) + id.length() + 1));

        assertThat(sha256(encrypted.get(repo.getType()), path, repo.getName()))
            .as(item.getPath())
            .isEqualTo(sha256(source, path, repo.getName()));
      }
    }
  }

  private static String sha256(
      final StorageStrategy strategy, final StoragePath path, final String repoName)
      throws IOException {
    try (InputStream in = strategy.get(path, repoName).orElseThrow().getInputStream()) {
      return HexFormat.of().formatHex(sha256(in.readAllBytes()));
    }
  }

  private static byte[] sha256(final byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private void write(final Repo repo, final String path) {
    this.registry
        .get(repo.getType())
        .write(
            repo.getName(),
            StoragePath.of(repo.getId(), path),
            new ByteArrayInputStream(path.getBytes(StandardCharsets.UTF_8)));
  }

  private void trash(final Repo repo, final String path) {
    this.write(repo, path);
    this.registry.get(repo.getType()).delete(StoragePath.of(repo.getId(), path));
  }

  private void publishEveryFormat() throws Exception {
    this.publishMaven();
    this.publishNpm();
    this.publishPypi();
    this.publishDocker();
    this.publishCargo();
    this.publishGo();
    this.publishHelm();
    this.publishNuGet();
    this.publishRuby();
  }

  private void publish(final AbstractMockHttpServletRequestBuilder<?> request) throws Exception {
    this.mockMvc
        .perform(request.header(AUTHORIZATION, this.protocolToken).with(protocolPort()))
        .andExpect(status().is2xxSuccessful());
  }

  private void publishMaven() throws Exception {
    final var repo = this.createRepo(RepoType.MAVEN);
    final var path = "com/acme/migrated/1.0/migrated-1.0.jar";
    final var jar = "migrated jar".getBytes(StandardCharsets.UTF_8);

    this.publish(
        put("/{repo}/" + path, repo.getName())
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .content(jar));
    this.published.add(new Published(repo.getName(), get("/{repo}/" + path, repo.getName()), jar));
  }

  private void publishNpm() throws Exception {
    final var repo = this.createRepo(RepoType.NPM);
    final var tarball = "migrated tarball".getBytes(StandardCharsets.UTF_8);

    this.publish(
        put("/{repo}/{pkg}", repo.getName(), "migrated")
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                NpmPublishBodies.body(
                    this.objectMapper, repo.getName(), "migrated", "1.0.0", Map.of(), tarball)));
    this.published.add(
        new Published(
            repo.getName(), get("/{repo}/migrated/-/migrated-1.0.0.tgz", repo.getName()), tarball));
  }

  private void publishPypi() throws Exception {
    final var repo = this.createRepo(RepoType.PYPI);
    final var file = "migrated-1.0.tar.gz";
    final var content = "sdist of migrated".getBytes(StandardCharsets.UTF_8);
    final var part = new MockPart("content", file, content);

    this.publish(
        post("/{repo}/", repo.getName())
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .with(
                request -> {
                  request.addPart(part);
                  return request;
                })
            .param(":action", "file_upload")
            .param("name", "migrated")
            .param("version", "1.0")
            .param("sha256_digest", HexFormat.of().formatHex(sha256(content))));
    this.published.add(
        new Published(
            repo.getName(), get("/{repo}/migrated/-/{file}", repo.getName(), file), content));
  }

  private void publishDocker() throws Exception {
    final var repo = this.createRepo(RepoType.DOCKER);
    final var layer = "migrated layer".getBytes(StandardCharsets.UTF_8);
    final var digest = "sha256:" + HexFormat.of().formatHex(sha256(layer));
    final var location =
        this.mockMvc
            .perform(
                post("/v2/{repo}/migrated/blobs/uploads/", repo.getName())
                    .header(AUTHORIZATION, this.protocolToken)
                    .with(protocolPort()))
            .andExpect(status().isAccepted())
            .andReturn()
            .getResponse()
            .getHeader("Location");

    assertThat(location).isNotNull();
    this.publish(
        put(
                "/v2/{repo}/migrated/blobs/uploads/{id}",
                repo.getName(),
                location.substring(location.lastIndexOf('/') + 1))
            .param("digest", digest)
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .content(layer));
    this.published.add(
        new Published(
            repo.getName(),
            get("/v2/{repo}/migrated/blobs/{digest}", repo.getName(), digest),
            layer));
  }

  private void publishCargo() throws Exception {
    final var repo = this.createRepo(RepoType.CARGO);
    final var metadata =
        ("{\"name\":\"migrated\",\"vers\":\"1.0.0\",\"deps\":[],\"features\":{},\"authors\":[],"
                + "\"description\":\"RPS-2970 fixture\",\"license\":\"MIT\"}")
            .getBytes(StandardCharsets.UTF_8);
    final var crate = tarGz("migrated-1.0.0/Cargo.toml", "[package]\nname = \"migrated\"\n");
    final var body = new ByteArrayOutputStream();

    body.writeBytes(u32le(metadata.length));
    body.writeBytes(metadata);
    body.writeBytes(u32le(crate.length));
    body.writeBytes(crate);
    this.publish(put("/{repo}/api/v1/crates/new", repo.getName()).content(body.toByteArray()));
    this.published.add(
        new Published(
            repo.getName(),
            get("/{repo}/api/v1/crates/migrated/1.0.0/download", repo.getName()),
            crate));
  }

  private void publishGo() throws Exception {
    final var repo = this.createRepo(RepoType.GOLANG);
    final var module = "example.com/migrated";
    final var zip =
        zip(
            Map.of(
                module + "@v1.0.0/go.mod",
                "module " + module + "\n\ngo 1.21\n",
                module + "@v1.0.0/migrated.go",
                "package migrated\n"));

    this.publish(
        put("/{repo}/" + module + "/@v/v1.0.0", repo.getName())
            .contentType("application/zip")
            .content(zip));
    this.published.add(
        new Published(
            repo.getName(), get("/{repo}/" + module + "/@v/v1.0.0.zip", repo.getName()), zip));
  }

  private void publishHelm() throws Exception {
    final var repo = this.createRepo(RepoType.HELM);
    final var tgz = chart("migrated", "1.0.0");

    this.publish(
        multipart(UPLOAD_PATH, repo.getName()).part(new MockPart("chart", "chart.tgz", tgz)));
    this.published.add(
        new Published(
            repo.getName(), get("/{repo}/charts/migrated-1.0.0.tgz", repo.getName()), tgz));
  }

  private void publishNuGet() throws Exception {
    final var repo = this.createRepo(RepoType.NUGET);
    final var nuspec =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://schemas.microsoft.com/packaging/2013/05/nuspec.xsd">
          <metadata>
            <id>Migrated</id>
            <version>1.0.0</version>
            <authors>Repsy</authors>
            <description>RPS-2970 fixture</description>
          </metadata>
        </package>
        """;
    final var nupkg =
        zip(
            Map.of(
                "[Content_Types].xml", "<Types/>",
                "_rels/.rels", "<Relationships/>",
                "Migrated.nuspec", nuspec,
                "lib/net8.0/Migrated.dll", "MZ migrated"));

    this.publish(
        multipart(HttpMethod.PUT, "/{repo}/v3/package", repo.getName())
            .part(new MockPart("package", "package.nupkg", nupkg)));
    this.published.add(
        new Published(
            repo.getName(),
            get("/{repo}/v3/package/migrated/1.0.0/migrated.1.0.0.nupkg", repo.getName()),
            nupkg));
  }

  private void publishRuby() throws Exception {
    final var repo = this.createRepo(RepoType.RUBY);
    final var bytes = gem("migrated", "1.0.0");

    this.publish(
        post(PUBLISH_PATH, repo.getName())
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .content(bytes));
    this.published.add(
        new Published(
            repo.getName(), get("/{repo}/gems/migrated-1.0.0.gem", repo.getName()), bytes));
  }

  private static byte[] u32le(final int value) {
    return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
  }

  private static byte[] tarGz(final String name, final String content) {
    final var bytes = new ByteArrayOutputStream();

    try (var tar = new TarArchiveOutputStream(new GzipCompressorOutputStream(bytes))) {
      final var data = content.getBytes(StandardCharsets.UTF_8);
      final var entry = new TarArchiveEntry(name);

      entry.setSize(data.length);
      tar.putArchiveEntry(entry);
      tar.write(data);
      tar.closeArchiveEntry();
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }

    return bytes.toByteArray();
  }

  private static byte[] zip(final Map<String, String> entries) {
    final var out = new ByteArrayOutputStream();

    try (var zip = new ZipOutputStream(out)) {
      for (final var entry : entries.entrySet()) {
        zip.putNextEntry(new ZipEntry(entry.getKey()));
        zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
      }
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }

    return out.toByteArray();
  }
}
