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
package io.repsy.os.server.protocols.docker.protocol.handlers;

import static io.repsy.os.server.protocols.docker.protocol.handlers.DockerWire.bytes;
import static io.repsy.os.server.protocols.docker.protocol.handlers.DockerWire.imageManifest;
import static io.repsy.os.server.protocols.docker.protocol.handlers.DockerWire.sha256;
import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.shared.VersionPolicyFixtures;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.repo.dtos.VersionPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.context.WebApplicationContext;

/**
 * RPS-2785: a Docker push by a new tag must follow the repo's version policy. A push by digest, a
 * tag on the exempt list and a tag the image already has are never checked.
 *
 * <p>The requests are the real wire protocol. {@link UsageUpdateService} is mocked: it is
 * {@code @Async} and cannot see this test's uncommitted rows.
 */
@DisplayName("Docker version policy (RPS-2785)")
class DockerVersionPolicyIT extends AbstractIT {

  private static final String IMAGE = "app";

  @Autowired private WebApplicationContext webApplicationContext;
  @MockitoBean private UsageUpdateService usageUpdateService;

  private DockerWire wire;

  @BeforeEach
  void setUpWire() {
    this.wire =
        new DockerWire(
            this.mockMvc,
            this.webApplicationContext,
            protocolPort(),
            this.adminProtocolBearerToken());
  }

  private Repo dockerRepo() {
    return this.seedRepo(RepoType.DOCKER, uniqueRepoName("docker-vp"));
  }

  private Repo withSemVer(final Repo repo, final String exemptTags) {
    VersionPolicyFixtures.setPolicy(
        this.jdbcTemplate, repo.getId(), VersionPolicy.SEMVER, null, exemptTags);

    return this.reloadRepo(repo.getName());
  }

  @Test
  @DisplayName("a new tag that is not SemVer is refused with 403 DENIED and nothing is tagged")
  void nonSemVerTagIsRefused() throws Exception {
    final var repo = this.withSemVer(this.dockerRepo(), null);
    this.wire.pushBlobsOf(repo, IMAGE, "layer-one");

    final var refused = this.wire.putImage(repo, IMAGE, "1.0", imageManifest("layer-one"));

    assertThat(refused.getStatus()).as(refused.getContentAsString()).isEqualTo(403);
    final var body = refused.getContentAsString();
    assertThat(JsonPath.<String>read(body, "$.errors[0].code")).isEqualTo("DENIED");
    assertThat(JsonPath.<String>read(body, "$.errors[0].detail"))
        .isEqualTo(VersionPolicyFixtures.VIOLATED);
    assertThat(this.wire.getManifest(repo, IMAGE, "1.0").getStatus()).isEqualTo(404);

    final var accepted = this.wire.putImage(repo, IMAGE, "1.0.0", imageManifest("layer-one"));

    assertThat(accepted.getStatus()).as(accepted.getContentAsString()).isEqualTo(201);
    assertThat(this.wire.getManifest(repo, IMAGE, "1.0.0").getStatus()).isEqualTo(200);
  }

  @Test
  @DisplayName("an exempt tag and a push by digest are not checked")
  void exemptTagAndDigestPushPass() throws Exception {
    final var repo = this.withSemVer(this.dockerRepo(), "latest,stable");
    this.wire.pushBlobsOf(repo, IMAGE, "layer-one");
    final var manifest = imageManifest("layer-one");

    final var latest = this.wire.putImage(repo, IMAGE, "latest", manifest);
    final var stable = this.wire.putImage(repo, IMAGE, "stable", manifest);
    final var byDigest = this.wire.putImage(repo, IMAGE, sha256(bytes(manifest)), manifest);

    assertThat(latest.getStatus()).as(latest.getContentAsString()).isEqualTo(201);
    assertThat(stable.getStatus()).as(stable.getContentAsString()).isEqualTo(201);
    assertThat(byDigest.getStatus()).as(byDigest.getContentAsString()).isEqualTo(201);
    assertThat(this.wire.putImage(repo, IMAGE, "nightly", manifest).getStatus()).isEqualTo(403);
  }

  @Test
  @DisplayName(
      "with no policy any tag is accepted, and that tag can still be re-pushed once one is set")
  void existingTagIsNotCheckedAfterThePolicyIsSwitchedOn() throws Exception {
    final var repo = this.dockerRepo();
    this.wire.pushBlobsOf(repo, IMAGE, "layer-one");
    final var first = this.wire.putImage(repo, IMAGE, "dev", imageManifest("layer-one"));
    assertThat(first.getStatus()).as("no policy: " + first.getContentAsString()).isEqualTo(201);

    final var enforced = this.withSemVer(repo, null);
    this.wire.pushBlobsOf(enforced, IMAGE, "layer-two");
    final var moved = this.wire.putImage(enforced, IMAGE, "dev", imageManifest("layer-two"));

    assertThat(moved.getStatus()).as(moved.getContentAsString()).isEqualTo(201);
    assertThat(this.wire.getManifest(enforced, IMAGE, "dev").getContentAsString())
        .isEqualTo(imageManifest("layer-two"));
  }
}
