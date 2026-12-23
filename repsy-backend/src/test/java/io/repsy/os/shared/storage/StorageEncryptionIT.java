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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.CONTENT_LENGTH;
import static org.springframework.http.HttpHeaders.RANGE;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.gateway.encryption.format.EncryptionAlgorithm;
import io.repsy.libs.storage.gateway.encryption.format.ObjectHeader;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.helm.HelmChartFixtures;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.storage.repositories.RepoStorageKeyRepository;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.TestPropertySource;

/**
 * RPS-2950: with the storage encryption on, a Maven deploy stores only ciphertext, a download and a
 * range download answer the plaintext, and the usage counts plaintext bytes. RPS-2967: the stored
 * paths hold no package name, version or file name, and the listings answer them in plaintext.
 */
@DisplayName("Storage encryption")
// The same properties as HstsHeaderIT, so the two classes share one context (ContextBudgetIT); the
// master key (repsy.crypto.keys.storage) is set for every IT in AbstractIT.
@TestPropertySource(
    properties = {"APP_HSTS_MAX_AGE=31536000", "repsy.storage.encryption.enabled=true"})
class StorageEncryptionIT extends AbstractIT {

  private static final String JAR = "com/example/enc/1.0/enc-1.0.jar";
  private static final String SHA1 = JAR + ".sha1";
  private static final int SIZE = 3 * 1024 * 1024 + 123;

  @Autowired private StorageStrategyRegistry storageStrategyRegistry;
  @Autowired private RepoStorageKeyRepository repoStorageKeyRepository;

  private Repo repo;

  @AfterEach
  void deleteKeys() {
    if (this.repo != null) {
      this.repoStorageKeyRepository.deleteAll(
          this.repoStorageKeyRepository.findAll().stream()
              .filter(key -> key.getRepoId().equals(this.repo.getId()))
              .toList());
    }
  }

  /** The file the object at {@code relative} of the repo is stored in: its path is encrypted. */
  private Path storedFile(final String relative) {
    final var strategy =
        (EncryptedStorageStrategy) this.storageStrategyRegistry.get(this.repo.getType());
    final var stored = strategy.storedPath(StoragePath.of(this.repo.getId(), relative));

    return storageDirOf(this.repo).resolve(stored.getRelativePath().getPath());
  }

  /** The names the storage lists in the directory {@code relative} of the repo. */
  private List<String> listed(final String relative) {
    return this.storageStrategyRegistry
        .get(this.repo.getType())
        .listDirectoryContents(StoragePath.of(this.repo.getId(), relative))
        .stream()
        .map(StorageItemInfo::getName)
        .toList();
  }

  /** Every name below the repo's storage directory, as the storage shows them. */
  private String storedNames() throws IOException {
    try (Stream<Path> walk = Files.walk(storageDirOf(this.repo))) {
      return String.join(
          "\n", walk.map(storageDirOf(this.repo)::relativize).map(Path::toString).toList());
    }
  }

  private void deploy(final String relative, final byte[] content) throws Exception {
    final var status =
        this.mockMvc
            .perform(
                put("/{repo}/{path}", this.repo.getName(), relative)
                    .header(AUTHORIZATION, this.adminProtocolBearerToken())
                    .content(content)
                    .with(protocolPort()))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).isEqualTo(200);
  }

  @Test
  @DisplayName("the stored paths name no package, version or file, and the listings do")
  void storedPathsNameNothing() throws Exception {
    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("enc-path"));
    this.deploy(JAR, new byte[] {1, 2, 3});
    // A POM would be registered in a transaction of its own, which cannot see this test's
    // uncommitted repo; a jar and its checksum are only stored.
    this.deploy(SHA1, "0a1b2c".getBytes(StandardCharsets.UTF_8));

    final List<String> stored;
    try (Stream<Path> walk = Files.walk(storageDirOf(this.repo))) {
      stored = walk.map(storageDirOf(this.repo)::relativize).map(Path::toString).toList();
    }
    assertThat(stored).hasSizeGreaterThanOrEqualTo(6);
    assertThat(String.join("\n", stored))
        .doesNotContain("example", "enc-1.0", "1.0/", ".jar", ".sha1");

    final var listing =
        this.mockMvc
            .perform(
                get("/{repo}/{path}/", this.repo.getName(), "com/example/enc/1.0")
                    .with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(listing.getStatus()).isEqualTo(200);
    assertThat(listing.getContentAsString()).contains("enc-1.0.jar", "enc-1.0.jar.sha1");
    assertThat(
            this.storageStrategyRegistry
                .get(RepoType.MAVEN)
                .listDirectoryContents(StoragePath.of(this.repo.getId(), "com/example/enc")))
        .extracting(StorageItemInfo::getName)
        .contains("1.0/");
  }

  /** The first and the last byte a {@code Range} header asks for in an object of {@code SIZE}. */
  private static long[] bounds(final String range) {
    final var spec = range.substring("bytes=".length());
    final int dash = spec.indexOf('-');

    if (dash == 0) {
      return new long[] {SIZE + Long.parseLong(spec), SIZE - 1L};
    }

    final long first = Long.parseLong(spec.substring(0, dash));
    final var last = spec.substring(dash + 1);

    return new long[] {first, last.isEmpty() ? SIZE - 1L : Long.parseLong(last)};
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "bytes=-1048576",
        "bytes=2097000-",
        "bytes=1048500-1048700",
        "bytes=0-0",
        "bytes=1048000-2098000"
      })
  @DisplayName("a range download answers the plaintext slice (RPS-2957)")
  void rangeDownloadsAnswerTheSlice(final String range) throws Exception {
    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("enc-rng"));
    final var content = new byte[SIZE];
    new Random(11).nextBytes(content);
    this.deploy(JAR, content);

    final var response =
        this.mockMvc
            .perform(
                get("/{repo}/{path}", this.repo.getName(), JAR)
                    .header(RANGE, range)
                    .with(protocolPort()))
            .andReturn()
            .getResponse();

    final var bounds = bounds(range);
    assertThat(response.getStatus()).isEqualTo(206);
    assertThat(response.getHeader("Content-Range"))
        .isEqualTo("bytes " + bounds[0] + "-" + bounds[1] + "/" + SIZE);
    assertThat(response.getContentAsByteArray())
        .isEqualTo(Arrays.copyOfRange(content, (int) bounds[0], (int) bounds[1] + 1));
  }

  @Test
  @DisplayName("every strategy of the registry encrypts")
  void everyStrategyEncrypts() {
    assertThat(this.storageStrategyRegistry.asMap().values())
        .hasSize(RepoType.values().length)
        .allSatisfy(strategy -> assertThat(strategy).isInstanceOf(EncryptedStorageStrategy.class));
  }

  @Test
  @DisplayName("a deploy stores ciphertext and a download answers the plaintext, also by range")
  void deployStoresCiphertext() throws Exception {
    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("enc-mvn"));
    final var content = new byte[SIZE];
    new Random(7).nextBytes(content);

    this.mockMvc
        .perform(
            put("/{repo}/{path}", this.repo.getName(), JAR)
                .header(AUTHORIZATION, this.adminProtocolBearerToken())
                .content(content)
                .with(protocolPort()))
        .andReturn();

    final var stored = Files.readAllBytes(this.storedFile(JAR));
    assertThat(stored).hasSize((int) EncryptionAlgorithm.objectSize(SIZE));
    final var header = ObjectHeader.parse(stored);
    assertThat(this.repoStorageKeyRepository.findById(header.keyId()))
        .hasValueSatisfying(key -> assertThat(key.getRepoId()).isEqualTo(this.repo.getId()));

    final var download =
        this.mockMvc
            .perform(get("/{repo}/{path}", this.repo.getName(), JAR).with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(download.getStatus()).isEqualTo(200);
    assertThat(download.getHeader(CONTENT_LENGTH)).isEqualTo(String.valueOf(SIZE));
    assertThat(download.getContentAsByteArray()).isEqualTo(content);

    final long start = 2L * 1024 * 1024 + 5;
    final var range =
        this.mockMvc
            .perform(
                get("/{repo}/{path}", this.repo.getName(), JAR)
                    .header(RANGE, "bytes=" + start + "-" + (start + 999))
                    .with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(range.getStatus()).isEqualTo(206);
    assertThat(range.getContentAsByteArray())
        .isEqualTo(Arrays.copyOfRange(content, (int) start, (int) start + 1000));

    // The repo's disk_usage column is updated by an @Async listener that cannot see this test's
    // uncommitted repo, so the usage is read where it is computed: the storage strategy.
    assertThat(
            this.storageStrategyRegistry
                .get(RepoType.MAVEN)
                .calculatePathUsage(StoragePath.of(this.repo.getId(), JAR)))
        .isEqualTo(SIZE);
  }

  @Test
  @DisplayName("a Maven group and a file name of 255 characters are stored and listed")
  void mavenNamesAtTheirLimits() throws Exception {
    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("enc-mvn-long"));
    final var group = "g".repeat(255);
    final var version = "1".repeat(255 - "lib-".length() - ".jar".length());
    final var fileName = "lib-" + version + ".jar";
    this.deploy(group + "/lib/1.0/lib-1.0.jar", new byte[] {1});
    this.deploy("com/acme/lib/" + version + "/" + fileName, new byte[] {2});

    assertThat(fileName).hasSize(255);
    assertThat(this.listed("")).contains(group + "/", "com/");
    assertThat(this.listed("com/acme/lib")).containsExactly(version + "/");
    final var listing =
        this.mockMvc
            .perform(
                get("/{repo}/{path}/", this.repo.getName(), "com/acme/lib/" + version)
                    .with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(listing.getStatus()).isEqualTo(200);
    assertThat(listing.getContentAsString()).contains(fileName);
    final var download =
        this.mockMvc
            .perform(
                get(
                        "/{repo}/{path}",
                        this.repo.getName(),
                        "com/acme/lib/" + version + "/" + fileName)
                    .with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(download.getContentAsByteArray()).containsExactly(2);
    assertThat(this.storedNames()).doesNotContain("gggggggg", "11111111");
  }

  @Test
  @DisplayName("a Go module path of 512 characters with a version of 100 is stored and listed")
  void goModuleAtItsLimits() throws Exception {
    this.repo = this.seedRepo(RepoType.GOLANG, uniqueRepoName("enc-go-long"));
    final var module = new StringBuilder("example.com");
    for (var i = 0; module.length() < 512; i++) {
      module.append(i % 51 == 0 ? '/' : 'a');
    }
    final var version = "v1.0.0-" + "a".repeat(100 - "v1.0.0-".length());

    final var upload =
        this.mockMvc
            .perform(
                put("/{repo}/" + module + "/@v/" + version, this.repo.getName())
                    .header(AUTHORIZATION, this.adminProtocolBearerToken())
                    .contentType("application/zip")
                    .content(goModuleZip(module.toString(), version))
                    .with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(upload.getStatus()).as(upload.getContentAsString()).isEqualTo(200);

    final var list =
        this.mockMvc
            .perform(
                get("/{repo}/" + module + "/@v/list", this.repo.getName()).with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(list.getContentAsString()).contains(version);
    assertThat(this.listed(module + "/@v"))
        .containsExactlyInAnyOrder(version + ".info", version + ".mod", version + ".zip");
    assertThat(this.storedNames()).doesNotContain("example", "aaaaaaaa", "@v");
  }

  @Test
  @DisplayName("a Helm chart named with 255 characters is stored and listed")
  void helmChartAtItsLimit() throws Exception {
    this.repo = this.seedRepo(RepoType.HELM, uniqueRepoName("enc-helm-long"));
    final var name = "n".repeat(255);

    final var upload =
        this.mockMvc
            .perform(
                multipart(HelmChartFixtures.UPLOAD_PATH, this.repo.getName())
                    .part(
                        new MockPart("chart", "chart.tgz", HelmChartFixtures.chart(name, "1.0.0")))
                    .header(AUTHORIZATION, this.adminProtocolBearerToken())
                    .with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(upload.getStatus()).as(upload.getContentAsString()).isBetween(200, 201);

    assertThat(this.listed("charts")).containsExactly(name + "-1.0.0.tgz");
    assertThat(this.storedNames()).doesNotContain("nnnnnnnn", ".tgz");
  }

  /** A module zip for {@code module} at {@code version}, with its go.mod and one source file. */
  private static byte[] goModuleZip(final String module, final String version) {
    final var out = new ByteArrayOutputStream();

    try (var zip = new ZipOutputStream(out)) {
      final var prefix = module + "@" + version + "/";
      zip.putNextEntry(new ZipEntry(prefix + "go.mod"));
      zip.write(("module " + module + "\n\ngo 1.22\n").getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry(prefix + "limits.go"));
      zip.write("package limits\n".getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }

    return out.toByteArray();
  }
}
