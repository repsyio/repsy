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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.cargo.shared.crate.repositories.CargoCrateMetaRepository;
import io.repsy.os.server.protocols.cargo.shared.crate.repositories.CargoCrateRepository;
import io.repsy.os.server.protocols.shared.VersionPolicyFixtures;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.repo.dtos.VersionPolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * RPS-2785: a {@code cargo publish} (always a new version) must follow the repo's version policy.
 * Cargo only takes SemVer, so a {@code REGEX} policy that refuses a pre-release is used.
 */
@DisplayName("Cargo version policy (RPS-2785)")
class CargoVersionPolicyIT extends AbstractIT {

  private static final String PUBLISH_PATH = "/{repo}/api/v1/crates/new";
  private static final String CRATE = "policy_crate";

  @Autowired private CargoCrateRepository crateRepository;
  @Autowired private CargoCrateMetaRepository crateMetaRepository;

  private Repo releaseOnlyCargoRepo() {
    final var repo = this.seedRepo(RepoType.CARGO, uniqueRepoName("cargo-vp"));
    VersionPolicyFixtures.setPolicy(
        this.jdbcTemplate, repo.getId(), VersionPolicy.REGEX, VersionPolicyFixtures.RELEASE_ONLY);

    return this.reloadRepo(repo.getName());
  }

  private static byte[] u32le(final int value) {
    return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
  }

  /** A well-formed publish body: JSON metadata, then a real gzipped-tar {@code .crate}. */
  private static byte[] publishBody(final String vers) {
    final var metadata =
        ("{\"name\":\"%s\",\"vers\":\"%s\",\"deps\":[],\"features\":{},\"authors\":[],"
                + "\"description\":\"RPS-2785 fixture\",\"license\":\"MIT\"}")
            .formatted(CRATE, vers)
            .getBytes(StandardCharsets.UTF_8);
    final var crate = crateArchive(vers);
    final var out = new ByteArrayOutputStream();

    out.writeBytes(u32le(metadata.length));
    out.writeBytes(metadata);
    out.writeBytes(u32le(crate.length));
    out.writeBytes(crate);

    return out.toByteArray();
  }

  private static byte[] crateArchive(final String vers) {
    final var bytes = new ByteArrayOutputStream();

    try (final var tar = new TarArchiveOutputStream(new GzipCompressorOutputStream(bytes))) {
      addEntry(tar, CRATE + "-" + vers + "/Cargo.toml", "[package]\nname = \"" + CRATE + "\"\n");
      addEntry(tar, CRATE + "-" + vers + "/src/lib.rs", "");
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

  private MockHttpServletResponse publish(final Repo repo, final String vers) throws Exception {
    return this.mockMvc
        .perform(
            put(PUBLISH_PATH, repo.getName())
                .with(protocolPort())
                .header(AUTHORIZATION, this.adminProtocolBearerToken())
                .content(publishBody(vers)))
        .andReturn()
        .getResponse();
  }

  private boolean isStored(final Repo repo, final String vers) {
    this.entityManager.flush();
    this.entityManager.clear();

    return this.crateRepository
        .findByRepoIdAndName(repo.getId(), CRATE)
        .flatMap(crate -> this.crateMetaRepository.findByCrateIdAndVersion(crate.getId(), vers))
        .isPresent();
  }

  @Test
  @DisplayName("a version the policy refuses is a 403 in cargo's error shape, nothing stored")
  void refusedVersionIsForbidden() throws Exception {
    final var repo = this.releaseOnlyCargoRepo();

    final var refused = this.publish(repo, "1.2.3-rc.1");

    final var body = refused.getContentAsString(StandardCharsets.UTF_8);
    assertThat(refused.getStatus()).as(body).isEqualTo(403);
    assertThat(JsonPath.<String>read(body, "$.errors[0].detail"))
        .isEqualTo(VersionPolicyFixtures.VIOLATED);
    assertThat(this.isStored(repo, "1.2.3-rc.1")).isFalse();
  }

  @Test
  @DisplayName("a version the policy accepts is published")
  void acceptedVersionIsPublished() throws Exception {
    final var repo = this.releaseOnlyCargoRepo();

    final var accepted = this.publish(repo, "1.2.3");

    assertThat(accepted.getStatus())
        .as(accepted.getContentAsString(StandardCharsets.UTF_8))
        .isEqualTo(200);
    assertThat(this.isStored(repo, "1.2.3")).isTrue();
  }
}
