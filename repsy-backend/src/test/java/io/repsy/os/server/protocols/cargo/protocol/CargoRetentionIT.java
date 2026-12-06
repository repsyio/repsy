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
package io.repsy.os.server.protocols.cargo.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.shared.RetentionFixtures;
import io.repsy.os.server.protocols.shared.retention.facades.RetentionPolicyFacade;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * RPS-2800: a retention run deletes crate versions through the panel's delete path, which removes
 * them (a yank would leave them in the index). The rules keep the newest versions of each crate,
 * the recent ones and the ones matching the keep pattern; a SemVer prerelease is a prerelease. The
 * sparse index stops listing a deleted version and the repo's disk usage gives its bytes back.
 *
 * <p>Runs without a test transaction: the run commits each deletion and the usage is updated on an
 * {@code @Async} thread. It deletes the repos and the user it commits.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Cargo retention policy (RPS-2800)")
class CargoRetentionIT extends AbstractIT {

  private static final String CRATE = "retcrate";
  private static final String OTHER = "othercrate";

  @Autowired private RetentionPolicyFacade retentionPolicyFacade;

  private final List<UUID> createdRepoIds = new ArrayList<>();
  private final List<UUID> createdUserIds = new ArrayList<>();

  private RetentionFixtures retention;
  private String protocolToken;
  private String repoName;
  private UUID repoId;

  @BeforeEach
  void createRepo() throws Exception {
    final var user =
        this.userTxService.create(uniqueUsername("cargo-ret"), UserRole.ADMIN, VALID_PASSWORD_HASH);
    this.createdUserIds.add(user.getId());

    this.protocolToken =
        this.protocolBearerTokenFor(this.userRepository.findById(user.getId()).orElseThrow());
    this.retention =
        new RetentionFixtures(
            this.mockMvc, this.jdbcTemplate, this.bearerTokenFor(user.getId(), user.getUsername()));
    this.repoName = uniqueRepoName("cargo-ret");
    this.repoId = this.retention.createRepo(RepoType.CARGO, this.repoName);
    this.createdRepoIds.add(this.repoId);
  }

  @AfterEach
  void deleteCommittedData() {
    // Every table that references a repo cascades on delete: crates, policy and run history.
    this.createdRepoIds.forEach(
        id -> this.jdbcTemplate.update("delete from repo where id = ?", id));
    this.createdRepoIds.clear();
    this.deleteCommittedUsers(this.createdUserIds);
    this.createdUserIds.clear();
  }

  private static byte[] u32le(final int value) {
    return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
  }

  /** A well-formed publish body: JSON metadata, then a real gzipped-tar {@code .crate}. */
  private static byte[] publishBody(final String name, final String vers) {
    final var metadata =
        ("{\"name\":\"%s\",\"vers\":\"%s\",\"deps\":[],\"features\":{},\"authors\":[],"
                + "\"description\":\"RPS-2800 fixture\",\"license\":\"MIT\"}")
            .formatted(name, vers)
            .getBytes(StandardCharsets.UTF_8);
    final var crate = crateArchive(name, vers);
    final var out = new ByteArrayOutputStream();

    out.writeBytes(u32le(metadata.length));
    out.writeBytes(metadata);
    out.writeBytes(u32le(crate.length));
    out.writeBytes(crate);

    return out.toByteArray();
  }

  private static byte[] crateArchive(final String name, final String vers) {
    final var bytes = new ByteArrayOutputStream();

    try (final var tar = new TarArchiveOutputStream(new GzipCompressorOutputStream(bytes))) {
      addEntry(tar, name + "-" + vers + "/Cargo.toml", "[package]\nname = \"" + name + "\"\n");
      addEntry(tar, name + "-" + vers + "/src/lib.rs", "");
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }

    return bytes.toByteArray();
  }

  private static void addEntry(
      final TarArchiveOutputStream tar, final String name, final String content)
      throws IOException {
    final var data = content.getBytes(StandardCharsets.UTF_8);
    final var entry = new TarArchiveEntry(name);

    entry.setSize(data.length);
    tar.putArchiveEntry(entry);
    tar.write(data);
    tar.closeArchiveEntry();
  }

  /** Publishes the version, then moves its publish time {@code daysAgo} days back. */
  private void publish(final String name, final String vers, final int daysAgo) throws Exception {
    final var response =
        this.mockMvc
            .perform(
                put("/{repo}/api/v1/crates/new", this.repoName)
                    .header(AUTHORIZATION, this.protocolToken)
                    .content(publishBody(name, vers))
                    .with(protocolPort()))
            .andReturn()
            .getResponse();

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);

    this.jdbcTemplate.update(
        """
        update cargo_crate_index set created_at = created_at - (? * interval '1 day')
        where vers = ? and crate_id in
          (select id from cargo_crate where repo_id = ? and name = ?)""",
        daysAgo,
        vers,
        this.repoId,
        name);
  }

  private MockHttpServletResponse read(final String path) throws Exception {
    return this.mockMvc
        .perform(
            get("/{repo}/" + path, this.repoName)
                .header(AUTHORIZATION, this.protocolToken)
                .with(protocolPort()))
        .andReturn()
        .getResponse();
  }

  /** The versions the sparse index lists for the crate ({@code xx/yy/name}). */
  private List<String> indexVersions(final String name) throws Exception {
    final var response = this.read(name.substring(0, 2) + "/" + name.substring(2, 4) + "/" + name);

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);

    return response
        .getContentAsString()
        .lines()
        .map(line -> JsonPath.<String>read(line, "$.vers"))
        .toList();
  }

  @Test
  @DisplayName(
      "a run deletes what the preview lists: old, unmatched versions past the newest of each crate")
  void runDeletesThePreviewedVersions() throws Exception {
    this.publish(CRATE, "0.9.0", 120);
    this.publish(CRATE, "1.0.0", 100);
    this.publish(CRATE, "1.1.0", 90);
    this.publish(CRATE, "1.2.0", 80);
    this.publish(CRATE, "1.3.0", 10);
    this.publish(CRATE, "2.0.0", 0);
    this.publish(OTHER, "3.0.0", 60);
    this.publish(OTHER, "4.0.0", 40);
    final var usageBefore = this.retention.settledDiskUsage(this.repoId);
    final var rules = RetentionFixtures.rules(1, 30, "1.0.0", false);
    this.retention.enablePolicy(this.repoName, rules);

    final var preview = this.retention.preview(this.repoName, rules);
    this.retentionPolicyFacade.runDuePolicies();

    assertThat(preview)
        .containsExactlyInAnyOrder(
            CRATE + "@0.9.0", CRATE + "@1.1.0", CRATE + "@1.2.0", OTHER + "@3.0.0");
    final var run = this.retention.onlyRun(this.repoName);
    assertThat(run)
        .containsEntry("status", "SUCCEEDED")
        .containsEntry("deletedVersions", 4)
        .containsEntry("failedVersions", 0);
    assertThat(this.retention.runVersions(this.repoName, run.get("id")))
        .containsExactlyInAnyOrderElementsOf(preview);
    assertThat(this.indexVersions(CRATE)).containsExactly("1.0.0", "1.3.0", "2.0.0");
    assertThat(this.indexVersions(OTHER)).containsExactly("4.0.0");
    assertThat(this.read("api/v1/crates/" + CRATE + "/0.9.0/download").getStatus()).isEqualTo(404);
    final var freedBytes = ((Number) run.get("freedBytes")).longValue();
    assertThat(freedBytes).isPositive();
    this.retention.awaitDiskUsage(this.repoId, usageBefore - freedBytes);
  }

  @Test
  @DisplayName("a prerelease-only run deletes old prereleases and keeps every release")
  void prereleaseOnlyRunKeepsReleases() throws Exception {
    this.publish(CRATE, "1.0.0", 50);
    this.publish(CRATE, "1.1.0-beta.1", 45);
    this.publish(CRATE, "1.1.0-beta.2", 44);
    this.publish(CRATE, "1.1.0-rc.1", 43);
    this.publish(CRATE, "1.1.0", 40);
    final var rules = RetentionFixtures.rules(1, 0, null, true);
    this.retention.enablePolicy(this.repoName, rules);

    final var preview = this.retention.preview(this.repoName, rules);
    this.retentionPolicyFacade.runDuePolicies();

    assertThat(preview).containsExactly(CRATE + "@1.1.0-beta.1", CRATE + "@1.1.0-beta.2");
    final var run = this.retention.onlyRun(this.repoName);
    assertThat(run).containsEntry("status", "SUCCEEDED").containsEntry("deletedVersions", 2);
    assertThat(this.indexVersions(CRATE)).containsExactly("1.0.0", "1.1.0-rc.1", "1.1.0");
  }
}
