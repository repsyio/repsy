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
package io.repsy.os.server.protocols.maven.ui.sources;

import static io.repsy.os.server.shared.http.BareBodyAssertions.expectNoContent;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.maven.shared.storage.services.MavenStorageService;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.server.protocols.shared.retention.services.RetentionPolicyFacade;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.maven.artifact.repository.metadata.Metadata;
import org.apache.maven.artifact.repository.metadata.SnapshotVersion;
import org.apache.maven.artifact.repository.metadata.io.xpp3.MetadataXpp3Reader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The Maven retention source end to end (RPS-2801): releases deployed over the protocol are pruned
 * by {@code keepLastN}, {@code keepDays} and {@code keepVersionRegex} through the panel's version
 * delete, and the timestamped builds of a {@code SNAPSHOT} are pruned down to the newest ones, with
 * the version-level {@code maven-metadata.xml} rewritten so the snapshot still resolves.
 *
 * <p>Runs without a test transaction: an accepted POM inserts its artifact row in its own
 * transaction, which cannot see an uncommitted repo row. It deletes the repos and users it commits;
 * the policy and its runs go with the repo.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Maven retention source: releases and SNAPSHOT builds (RPS-2801)")
class MavenRetentionIT extends AbstractIT {

  private static final String LIB = "com/acme/lib/";
  private static final String APP = "com/acme/app/";
  private static final String SNAPSHOT = "2.0-SNAPSHOT";
  private static final String SNAPSHOT_DIR = APP + SNAPSHOT + "/";
  private static final String METADATA = "maven-metadata.xml";
  private static final Duration SETTLE = Duration.ofSeconds(20);

  @Autowired private RepoTxService repoTxService;
  @Autowired private MavenStorageService mavenStorageService;
  @Autowired private RetentionPolicyFacade retentionPolicyFacade;
  @Autowired private MavenRetentionVersionSource source;
  @Autowired private ObjectMapper objectMapper;

  private final List<UUID> createdRepoIds = new ArrayList<>();
  private final List<UUID> createdUserIds = new ArrayList<>();

  private Repo repo;
  private User admin;

  @BeforeEach
  void setUp() throws Exception {
    final var name = uniqueRepoName("mvn-ret");
    final var created = this.repoTxService.createRepo(name, RepoType.MAVEN, false, null);
    this.createdRepoIds.add(created.getId());
    this.mavenStorageService.createRepo(created.getId());
    this.repo = this.repoRepository.findByName(name).orElseThrow();

    final var userInfo =
        this.userTxService.create(uniqueUsername("mvn-ret"), UserRole.ADMIN, VALID_PASSWORD_HASH);
    this.createdUserIds.add(userInfo.getId());
    this.admin = this.userRepository.findById(userInfo.getId()).orElseThrow();

    expectNoContent(
        this.mockMvc.perform(
            put("/api/repos/{name}/settings", name)
                .header(AUTHORIZATION, this.bearerTokenFor(this.admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"privateRepo":false,"allowOverride":true,"releases":true,"snapshots":true,\
                    "securityScanEnabled":false}""")
                .with(apiPort())));
  }

  @AfterEach
  void deleteCommittedData() {
    // Every table that references a repo cascades on delete: the artifacts, the policy, the runs.
    this.createdRepoIds.forEach(
        id -> this.jdbcTemplate.update("delete from repo where id = ?", id));
    this.createdRepoIds.clear();
    this.deleteCommittedUsers(this.createdUserIds);
    this.createdUserIds.clear();
  }

  // -------------------------------------------------------------------------------------------
  // Deploying over the protocol
  // -------------------------------------------------------------------------------------------

  private void upload(final String path, final String body) throws Exception {
    final var status =
        this.mockMvc
            .perform(
                put("/{repo}/{path}", this.repo.getName(), path)
                    .header(AUTHORIZATION, this.protocolBearerTokenFor(this.admin))
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .content(body)
                    .with(protocolPort()))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).as("PUT %s", path).isEqualTo(200);
  }

  private MvcResult download(final String path) throws Exception {
    return this.mockMvc
        .perform(
            get("/{repo}/{path}", this.repo.getName(), path)
                .header(AUTHORIZATION, this.protocolBearerTokenFor(this.admin))
                .with(protocolPort()))
        .andReturn();
  }

  private int downloadStatus(final String path) throws Exception {
    return this.download(path).getResponse().getStatus();
  }

  private String downloadText(final String path) throws Exception {
    final var result = this.download(path);

    assertThat(result.getResponse().getStatus()).as("GET %s", path).isEqualTo(200);

    return result.getResponse().getContentAsString();
  }

  private static String pom(final String artifactId, final String version) {
    return """
        <project>
          <modelVersion>4.0.0</modelVersion>
          <groupId>com.acme</groupId>
          <artifactId>%s</artifactId>
          <version>%s</version>
          <packaging>jar</packaging>
        </project>
        """
        .formatted(artifactId, version);
  }

  private void deployRelease(final String artifactId, final String version) throws Exception {
    final var dir = "com/acme/" + artifactId + "/" + version + "/" + artifactId + "-" + version;

    this.upload(dir + ".pom", pom(artifactId, version));
    this.upload(dir + ".jar", "jar of " + version);
  }

  private static String build(final int number) {
    return "2.0-2020010%d.101010-%d".formatted(number, number);
  }

  /** One {@code mvn deploy} of a snapshot build: its POM, jar, jar checksum and sources jar. */
  private void deploySnapshotBuild(final int number) throws Exception {
    final var file = SNAPSHOT_DIR + "app-" + build(number);

    this.upload(file + ".pom", pom("app", SNAPSHOT));
    this.upload(file + ".jar", "jar of build " + number);
    this.upload(file + ".jar.sha1", DigestUtils.sha1Hex("jar of build " + number));
    this.upload(file + "-sources.jar", "sources of build " + number);
  }

  private static String snapshotVersion(
      final String extension, final String classifier, final int number) {
    return """
        <snapshotVersion>%s<extension>%s</extension><value>%s</value>\
        <updated>2020010%d101010</updated></snapshotVersion>"""
        .formatted(
            classifier.isEmpty() ? "" : "<classifier>" + classifier + "</classifier>",
            extension,
            build(number),
            number);
  }

  /** The version-level metadata Maven writes after the last of {@code builds} builds. */
  private static String snapshotMetadata(final int builds) {
    final var versions = new StringBuilder();

    for (int number = 1; number <= builds; number++) {
      versions
          .append(snapshotVersion("jar", "", number))
          .append(snapshotVersion("pom", "", number))
          .append(snapshotVersion("jar", "sources", number));
    }

    return """
        <metadata modelVersion="1.1.0"><groupId>com.acme</groupId><artifactId>app</artifactId>\
        <version>2.0-SNAPSHOT</version><versioning><snapshot><timestamp>2020010%d.101010</timestamp>\
        <buildNumber>%d</buildNumber></snapshot><lastUpdated>2020010%d101010</lastUpdated>\
        <snapshotVersions>%s</snapshotVersions></versioning></metadata>"""
        .formatted(builds, builds, builds, versions);
  }

  private static String artifactMetadata(final String artifactId, final String... versions) {
    final var listed = new StringBuilder();

    for (final var version : versions) {
      listed.append("<version>").append(version).append("</version>");
    }

    return """
        <metadata><groupId>com.acme</groupId><artifactId>%s</artifactId><versioning>\
        <versions>%s</versions><lastUpdated>20200101101010</lastUpdated></versioning></metadata>"""
        .formatted(artifactId, listed);
  }

  private void backdate(final String artifactId, final String version, final Duration age) {
    this.jdbcTemplate.update(
        """
        update maven_artifact_version set created_at = ? where version_name = ? and artifact_id in
        (select id from maven_artifact where repo_id = ? and artifact_name = ?)""",
        Timestamp.from(Instant.now().minus(age)),
        version,
        this.repo.getId(),
        artifactId);
  }

  // -------------------------------------------------------------------------------------------
  // The policy, the run and the usage
  // -------------------------------------------------------------------------------------------

  private void enablePolicy(final String rules) throws Exception {
    this.mockMvc
        .perform(
            patch("/api/repos/{name}/retention-policy/status", this.repo.getName())
                .header(AUTHORIZATION, this.bearerTokenFor(this.admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}")
                .with(apiPort()))
        .andExpect(status().isOk());
    this.mockMvc
        .perform(
            put("/api/repos/{name}/retention-policy", this.repo.getName())
                .header(AUTHORIZATION, this.bearerTokenFor(this.admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content(rules)
                .with(apiPort()))
        .andExpect(status().isOk());
  }

  private JsonNode lastRun() throws Exception {
    final var body =
        this.mockMvc
            .perform(
                get("/api/repos/{name}/retention-policy/runs", this.repo.getName())
                    .header(AUTHORIZATION, this.bearerTokenFor(this.admin))
                    .with(apiPort()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    final var content = this.objectMapper.readTree(body).get("content");

    assertThat(content.size()).isEqualTo(1);

    return content.get(0);
  }

  private long diskUsage() {
    final var usage =
        this.jdbcTemplate.queryForObject(
            "select disk_usage from repo where id = ?", Long.class, this.repo.getId());

    return usage == null ? 0L : usage;
  }

  private long storedBytes() {
    try (Stream<Path> files = Files.walk(storageDirOf(this.repo))) {
      return files
          .filter(Files::isRegularFile)
          .mapToLong(
              file -> {
                try {
                  return Files.size(file);
                } catch (final IOException e) {
                  throw new UncheckedIOException(e);
                }
              })
          .sum();
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Waits for the asynchronous usage updates to land: the usage is then what storage holds. */
  private long settledUsage() {
    await().atMost(SETTLE).until(() -> this.diskUsage() == this.storedBytes());

    return this.diskUsage();
  }

  private static Metadata parse(final String xml) throws Exception {
    return new MetadataXpp3Reader()
        .read(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
  }

  // -------------------------------------------------------------------------------------------
  // Tests
  // -------------------------------------------------------------------------------------------

  @Test
  @DisplayName(
      "releases are pruned by keepLastN, keepDays and keepVersionRegex through the version delete")
  void releasesFollowTheRules() throws Exception {
    for (final var version : List.of("1.0", "1.1", "1.2", "1.3")) {
      this.deployRelease("lib", version);
    }
    this.upload(LIB + METADATA, artifactMetadata("lib", "1.0", "1.1", "1.2", "1.3"));
    this.backdate("lib", "1.0", Duration.ofDays(40));
    this.backdate("lib", "1.1", Duration.ofDays(30));
    this.backdate("lib", "1.2", Duration.ofDays(10));
    this.backdate("lib", "1.3", Duration.ofDays(5));
    final var before = this.settledUsage();

    // 1.3 is the newest, 1.2 is younger than 15 days and 1.0 matches the keep pattern: only 1.1
    // goes.
    this.enablePolicy(
        """
        {"cadence":"DAILY","packageRegex":"com\\\\.acme:lib","keepVersionRegex":"1\\\\.0",\
        "keepLastN":1,"keepDays":15,"prereleaseOnly":false}""");
    this.retentionPolicyFacade.runDuePolicies();

    assertThat(this.downloadStatus(LIB + "1.1/lib-1.1.jar")).isEqualTo(404);
    assertThat(this.downloadStatus(LIB + "1.1/lib-1.1.pom")).isEqualTo(404);
    assertThat(this.downloadStatus(LIB + "1.0/lib-1.0.jar")).isEqualTo(200);
    assertThat(this.downloadStatus(LIB + "1.2/lib-1.2.jar")).isEqualTo(200);
    assertThat(this.downloadStatus(LIB + "1.3/lib-1.3.jar")).isEqualTo(200);

    final var versions = parse(this.downloadText(LIB + METADATA)).getVersioning().getVersions();

    assertThat(versions).containsExactly("1.0", "1.2", "1.3");
    assertThat(this.settledUsage()).isLessThan(before);

    final var run = this.lastRun();

    assertThat(run.get("status").asString()).isEqualTo("SUCCEEDED");
    assertThat(run.get("deletedVersions").asInt()).isEqualTo(1);
    assertThat(run.get("failedVersions").asInt()).isZero();
    assertThat(run.get("freedBytes").asLong()).isPositive();
  }

  @Test
  @DisplayName(
      "the builds of a SNAPSHOT are pruned to the newest ones and the snapshot still resolves")
  void snapshotBuildsArePruned() throws Exception {
    this.deployRelease("app", "0.9");
    for (int number = 1; number <= 4; number++) {
      this.deploySnapshotBuild(number);
    }
    this.upload(SNAPSHOT_DIR + METADATA, snapshotMetadata(4));
    this.upload(SNAPSHOT_DIR + METADATA + ".sha1", DigestUtils.sha1Hex(snapshotMetadata(4)));
    this.upload(APP + METADATA, artifactMetadata("app", "0.9", SNAPSHOT));
    this.backdate("app", "0.9", Duration.ofDays(400));
    final var before = this.settledUsage();

    // Only prereleases: the old release 0.9 stays; builds 1 and 2 go, 3 and 4 stay.
    this.enablePolicy(
        """
        {"cadence":"WEEKLY","packageRegex":".*","keepLastN":2,"keepDays":30,\
        "prereleaseOnly":true}""");
    this.retentionPolicyFacade.runDuePolicies();

    for (final var suffix : List.of(".jar", ".pom", ".jar.sha1", "-sources.jar")) {
      assertThat(this.downloadStatus(SNAPSHOT_DIR + "app-" + build(1) + suffix))
          .as(build(1) + suffix)
          .isEqualTo(404);
    }
    assertThat(this.downloadStatus(SNAPSHOT_DIR + "app-" + build(2) + ".jar")).isEqualTo(404);
    assertThat(this.downloadStatus(SNAPSHOT_DIR + "app-" + build(3) + ".jar")).isEqualTo(200);
    assertThat(this.downloadStatus(APP + "0.9/app-0.9.jar")).isEqualTo(200);

    final var xml = this.downloadText(SNAPSHOT_DIR + METADATA);
    final var versioning = parse(xml).getVersioning();

    assertThat(versioning.getSnapshotVersions())
        .extracting(SnapshotVersion::getVersion)
        .containsOnly(build(3), build(4));
    assertThat(versioning.getSnapshot().getBuildNumber()).isEqualTo(4);
    assertThat(this.downloadText(SNAPSHOT_DIR + METADATA + ".sha1"))
        .isEqualTo(DigestUtils.sha1Hex(xml));
    assertThat(this.downloadText(SNAPSHOT_DIR + "app-2.0-SNAPSHOT.jar"))
        .isEqualTo("jar of build 4");
    assertThat(this.settledUsage()).isLessThan(before);

    final var run = this.lastRun();

    assertThat(run.get("status").asString()).isEqualTo("SUCCEEDED");
    assertThat(run.get("deletedVersions").asInt()).isEqualTo(2);
  }

  @Test
  @DisplayName(
      "the only release and the newest snapshot build are pinned, and the newest build is refused")
  void theNewestBuildAndTheOnlyReleaseArePinned() throws Exception {
    this.deployRelease("app", "1.0");
    this.deploySnapshotBuild(1);
    this.deploySnapshotBuild(2);
    final var repoInfo = this.repoTxService.getRepo(this.repo.getId());

    final var versions = this.source.findVersions(repoInfo);

    assertThat(versions)
        .extracting(RetentionVersion::groupKey, RetentionVersion::version, RetentionVersion::pinned)
        .containsExactlyInAnyOrder(
            tuple("com.acme:app", "1.0", true),
            tuple("com.acme:app:" + SNAPSHOT, build(1), false),
            tuple("com.acme:app:" + SNAPSHOT, build(2), true));

    final var newest =
        versions.stream().filter(v -> v.version().equals(build(2))).findFirst().orElseThrow();

    assertThat(newest.prerelease()).isTrue();
    assertThat(newest.size()).isPositive();
    assertThatThrownBy(() -> this.source.deleteVersion(repoInfo, newest))
        .isInstanceOf(IllegalStateException.class);
    assertThat(this.downloadStatus(SNAPSHOT_DIR + "app-" + build(2) + ".jar")).isEqualTo(200);
  }
}
