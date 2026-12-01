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
package io.repsy.os.server.protocols.helm;

import static io.repsy.os.server.protocols.helm.HelmChartFixtures.OCI_CONFIG_TYPE;
import static io.repsy.os.server.protocols.helm.HelmChartFixtures.OCI_LAYER_TYPE;
import static io.repsy.os.server.protocols.helm.HelmChartFixtures.OCI_MANIFEST_TYPE;
import static io.repsy.os.server.protocols.helm.HelmChartFixtures.UPLOAD_PATH;
import static io.repsy.os.server.protocols.helm.HelmChartFixtures.chart;
import static io.repsy.os.server.protocols.helm.HelmChartFixtures.digest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.helm.shared.storage.services.HelmStorageService;
import io.repsy.os.server.protocols.shared.VersionPolicyFixtures;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.repo.dtos.VersionPolicy;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * RPS-2785: a new Helm chart version, pushed classic or OCI, must follow the repo's version policy.
 * Helm only takes SemVer, so a {@code REGEX} policy that refuses a pre-release is used.
 */
@DisplayName("Helm version policy (RPS-2785)")
class HelmVersionPolicyIT extends AbstractIT {

  private static final String CHART = "payments";
  private static final String OCTET_STREAM = "application/octet-stream";

  /** {@code @Async}, so it cannot see this class's uncommitted rows. */
  @MockitoBean private UsageUpdateService usageUpdateService;

  @Autowired private RepoTxService repoTxService;
  @Autowired private HelmStorageService helmStorageService;

  private Repo releaseOnlyHelmRepo() {
    final var repo = this.seedRepo(RepoType.HELM, uniqueRepoName("helm-vp"));
    VersionPolicyFixtures.setPolicy(
        this.jdbcTemplate, repo.getId(), VersionPolicy.REGEX, VersionPolicyFixtures.RELEASE_ONLY);

    return this.reloadRepo(repo.getName());
  }

  private MockHttpServletResponse uploadClassic(final Repo repo, final byte[] chartBytes)
      throws Exception {
    return this.uploadClassic(repo, chartBytes, this.adminProtocolBearerToken());
  }

  private MockHttpServletResponse uploadClassic(
      final Repo repo, final byte[] chartBytes, final String token) throws Exception {
    return this.mockMvc
        .perform(
            multipart(UPLOAD_PATH, repo.getName())
                .part(new MockPart("chart", "chart.tgz", chartBytes))
                .header(AUTHORIZATION, token)
                .with(protocolPort()))
        .andReturn()
        .getResponse();
  }

  private String indexYaml(final Repo repo, final String token) throws Exception {
    return this.mockMvc
        .perform(
            get("/{repo}/index.yaml", repo.getName())
                .header(AUTHORIZATION, token)
                .with(protocolPort()))
        .andReturn()
        .getResponse()
        .getContentAsString(StandardCharsets.UTF_8);
  }

  private int storedVersions(final Repo repo, final String version) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      this.entityManager.flush();
    }

    return this.jdbcTemplate.queryForObject(
        """
        select count(*) from helm_chart_version v join helm_chart c on c.id = v.chart_id
          where c.repo_id = ? and c.name = ? and v.version = ?
        """,
        Integer.class,
        repo.getId(),
        CHART,
        version);
  }

  private MockHttpServletResponse uploadBlob(final Repo repo, final byte[] bytes) throws Exception {
    final var token = this.adminProtocolBearerToken();
    final var start =
        this.mockMvc
            .perform(
                post("/v2/{repo}/{name}/blobs/uploads/", repo.getName(), CHART)
                    .header(AUTHORIZATION, token)
                    .with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(start.getStatus()).as("blob upload start").isEqualTo(202);
    final var location = start.getHeader("Location");
    final var uploadId = location.substring(location.lastIndexOf('/') + 1);

    return this.mockMvc
        .perform(
            put("/v2/{repo}/{name}/blobs/uploads/{id}", repo.getName(), CHART, uploadId)
                .param("digest", digest("SHA-256", bytes))
                .contentType(OCTET_STREAM)
                .content(bytes)
                .header(AUTHORIZATION, token)
                .with(protocolPort()))
        .andReturn()
        .getResponse();
  }

  private MockHttpServletResponse pushOci(
      final Repo repo, final String reference, final byte[] chartBytes) throws Exception {
    final var upload = this.uploadBlob(repo, chartBytes);
    assertThat(upload.getStatus()).as("chart layer upload").isEqualTo(201);

    return this.mockMvc
        .perform(
            put("/v2/{repo}/{name}/manifests/{reference}", repo.getName(), CHART, reference)
                .contentType(OCI_MANIFEST_TYPE)
                .content(ociManifest(chartBytes))
                .header(AUTHORIZATION, this.adminProtocolBearerToken())
                .with(protocolPort()))
        .andReturn()
        .getResponse();
  }

  private static String ociManifest(final byte[] chartBytes) {
    final var config = "{}".getBytes(StandardCharsets.UTF_8);
    return ("{\"schemaVersion\":2,\"mediaType\":\"%s\",\"config\":{\"mediaType\":\"%s\","
            + "\"digest\":\"%s\",\"size\":%d},\"layers\":[{\"mediaType\":\"%s\","
            + "\"digest\":\"%s\",\"size\":%d}]}")
        .formatted(
            OCI_MANIFEST_TYPE,
            OCI_CONFIG_TYPE,
            digest("SHA-256", config),
            config.length,
            OCI_LAYER_TYPE,
            digest("SHA-256", chartBytes),
            chartBytes.length);
  }

  /**
   * Runs without a test transaction: the refused upload rolls back its own row, which a test
   * transaction would keep visible. Deletes the repo it commits.
   */
  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  @DisplayName("a classic upload of a version the policy refuses is a 403 and stores nothing")
  void classicUploadOfARefusedVersionIsForbidden() throws Exception {
    final var name = uniqueRepoName("helm-vp");
    final var created = this.repoTxService.createRepo(name, RepoType.HELM, false, null);

    try {
      this.helmStorageService.createRepo(created.getId());
      VersionPolicyFixtures.setPolicy(
          this.jdbcTemplate,
          created.getId(),
          VersionPolicy.REGEX,
          VersionPolicyFixtures.RELEASE_ONLY);
      final var repo = this.repoRepository.findByName(name).orElseThrow();
      // The seeded admin: creating a user needs a transaction.
      final var token = this.protocolBearerTokenFor(this.seededAdmin());

      final var refused = this.uploadClassic(repo, chart(CHART, "1.2.3-rc.1"), token);

      assertThat(refused.getStatus()).as(refused.getContentAsString()).isEqualTo(403);
      assertThat(refused.getContentAsString()).contains(VersionPolicyFixtures.VIOLATED);
      assertThat(this.storedVersions(repo, "1.2.3-rc.1")).isZero();
      assertThat(this.indexYaml(repo, token)).doesNotContain("1.2.3-rc.1");

      final var accepted = this.uploadClassic(repo, chart(CHART, "1.2.3"), token);

      assertThat(accepted.getStatus()).as(accepted.getContentAsString()).isBetween(200, 299);
      assertThat(this.storedVersions(repo, "1.2.3")).isOne();
    } finally {
      // Every table that references a repo cascades on delete, so this takes the charts with it.
      this.jdbcTemplate.update("delete from repo where id = ?", created.getId());
    }
  }

  @Test
  @DisplayName("an OCI push of a version the policy refuses is a 403 DENIED and stores nothing")
  void ociPushOfARefusedVersionIsDenied() throws Exception {
    final var repo = this.releaseOnlyHelmRepo();

    final var refused = this.pushOci(repo, "1.2.3-rc.1", chart(CHART, "1.2.3-rc.1"));

    assertThat(refused.getStatus()).as(refused.getContentAsString()).isEqualTo(403);
    final var body = refused.getContentAsString();
    assertThat(JsonPath.<String>read(body, "$.errors[0].code")).isEqualTo("DENIED");
    assertThat(JsonPath.<String>read(body, "$.errors[0].detail"))
        .isEqualTo(VersionPolicyFixtures.VIOLATED);
    assertThat(this.storedVersions(repo, "1.2.3-rc.1")).isZero();

    final var accepted = this.pushOci(repo, "1.2.3", chart(CHART, "1.2.3"));

    assertThat(accepted.getStatus()).as(accepted.getContentAsString()).isEqualTo(201);
    assertThat(this.storedVersions(repo, "1.2.3")).isOne();
  }

  @Test
  @DisplayName("a classic re-upload of a version stored before the policy is not checked")
  void classicReUploadOfAnExistingVersionIsNotChecked() throws Exception {
    final var repo = this.seedRepo(RepoType.HELM, uniqueRepoName("helm-vp"));
    final var first = this.uploadClassic(repo, chart(CHART, "1.2.3-rc.1"));
    assertThat(first.getStatus()).as(first.getContentAsString()).isBetween(200, 299);
    VersionPolicyFixtures.setPolicy(
        this.jdbcTemplate, repo.getId(), VersionPolicy.REGEX, VersionPolicyFixtures.RELEASE_ONLY);
    final var enforced = this.reloadRepo(repo.getName());

    final var again = this.uploadClassic(enforced, chart(CHART, "1.2.3-rc.1", "2.0", null));

    assertThat(again.getStatus()).as(again.getContentAsString()).isBetween(200, 299);
    assertThat(this.storedVersions(enforced, "1.2.3-rc.1")).isOne();
  }
}
