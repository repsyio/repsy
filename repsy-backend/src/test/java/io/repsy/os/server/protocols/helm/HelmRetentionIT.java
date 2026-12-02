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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.os.server.protocols.shared.AbstractRetentionSourceIT;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockPart;

/** Charts pushed the classic way and as OCI are both versions of the policy. */
@DisplayName("The retention policy of a Helm repo (RPS-2800)")
class HelmRetentionIT extends AbstractRetentionSourceIT {

  private static final String CHART = "retention-chart";
  private static final Pattern INDEX_VERSION = Pattern.compile("^\\s+version: \"?([^\"]+)\"?$");

  private void backdate(final Repo repo, final String version, final int days) {
    this.jdbcTemplate.update(
        """
        update helm_chart_version v set created_at = ? from helm_chart c
          where c.id = v.chart_id and c.repo_id = ? and c.name = ? and v.version = ?""",
        daysAgo(days),
        repo.getId(),
        CHART,
        version);
  }

  /** Uploads the version through {@code /api/charts} and dates it {@code days} days back. */
  private void publish(final Repo repo, final String version, final int days) throws Exception {
    this.mockMvc
        .perform(
            multipart(UPLOAD_PATH, repo.getName())
                .part(new MockPart("chart", "chart.tgz", chart(CHART, version)))
                .header(AUTHORIZATION, this.protocolToken)
                .with(protocolPort()))
        .andExpect(status().is2xxSuccessful());
    this.backdate(repo, version, days);
  }

  /** Pushes the version as an OCI artifact tagged with it and dates it {@code days} days back. */
  private void publishOci(final Repo repo, final String version, final int days) throws Exception {
    final var chartBytes = chart(CHART, version);
    final var location =
        this.mockMvc
            .perform(
                post("/v2/{repo}/{name}/blobs/uploads/", repo.getName(), CHART)
                    .header(AUTHORIZATION, this.protocolToken)
                    .with(protocolPort()))
            .andExpect(status().isAccepted())
            .andReturn()
            .getResponse()
            .getHeader("Location");
    final var uploadId = location.substring(location.lastIndexOf('/') + 1);
    this.mockMvc
        .perform(
            put("/v2/{repo}/{name}/blobs/uploads/{id}", repo.getName(), CHART, uploadId)
                .param("digest", digest("SHA-256", chartBytes))
                .contentType("application/octet-stream")
                .content(chartBytes)
                .header(AUTHORIZATION, this.protocolToken)
                .with(protocolPort()))
        .andExpect(status().isCreated());
    this.mockMvc
        .perform(
            put("/v2/{repo}/{name}/manifests/{reference}", repo.getName(), CHART, version)
                .contentType(OCI_MANIFEST_TYPE)
                .content(ociManifest(chartBytes))
                .header(AUTHORIZATION, this.protocolToken)
                .with(protocolPort()))
        .andExpect(status().isCreated());
    this.backdate(repo, version, days);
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

  private List<String> storedVersions(final Repo repo) {
    return this.jdbcTemplate.queryForList(
        """
        select v.version from helm_chart_version v join helm_chart c on c.id = v.chart_id
          where c.repo_id = ?""",
        String.class,
        repo.getId());
  }

  /** The versions {@code index.yaml} lists. */
  private List<String> indexVersions(final Repo repo) throws Exception {
    final var body =
        this.mockMvc
            .perform(
                get("/{repo}/index.yaml", repo.getName())
                    .header(AUTHORIZATION, this.protocolToken)
                    .with(protocolPort()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    return body.lines()
        .map(INDEX_VERSION::matcher)
        .filter(Matcher::matches)
        .map(m -> m.group(1))
        .toList();
  }

  private int manifestStatus(final Repo repo, final String reference) throws Exception {
    return this.mockMvc
        .perform(
            get("/v2/{repo}/{name}/manifests/{reference}", repo.getName(), CHART, reference)
                .header(AUTHORIZATION, this.protocolToken)
                .header("Accept", OCI_MANIFEST_TYPE)
                .with(protocolPort()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  @Test
  @DisplayName("keepLastN and keepDays delete old classic and OCI versions; index and usage too")
  void keepLastNAndKeepDaysDeleteTheOldVersions() throws Exception {
    final var repo = this.createRepo(RepoType.HELM);
    this.publish(repo, "1.0.0", 90);
    this.publishOci(repo, "1.1.0", 60);
    this.publish(repo, "1.2.0", 10);
    this.publish(repo, "1.3.0", 5);
    this.publish(repo, "2.0.0", 0);
    assertThat(this.manifestStatus(repo, "1.1.0")).isEqualTo(200);
    final var usageBefore = this.settledDiskUsage(repo);
    final var rules = rules(2, 30, null, false);
    this.enable(repo, rules);

    final var previewed = this.preview(repo, rules);
    this.run(repo);

    assertThat(previewed).containsExactly("1.0.0", "1.1.0");
    assertThat(this.storedVersions(repo)).containsExactlyInAnyOrder("1.2.0", "1.3.0", "2.0.0");
    assertThat(this.indexVersions(repo)).containsExactlyInAnyOrder("1.2.0", "1.3.0", "2.0.0");
    assertThat(this.manifestStatus(repo, "1.1.0")).isEqualTo(404);
    final var run = this.lastRun(repo);
    assertThat(run)
        .containsEntry("status", "SUCCEEDED")
        .containsEntry("deletedVersions", 2)
        .containsEntry("failedVersions", 0);
    assertThat(this.runVersions(repo, run.get("id")))
        .containsExactlyInAnyOrderElementsOf(previewed);
    assertThat(freedBytes(run)).isPositive();
    this.awaitDiskUsage(repo, usageBefore - freedBytes(run));
  }

  @Test
  @DisplayName("prereleaseOnly keeps the releases and keepVersionRegex keeps what it matches")
  void prereleaseOnlyAndKeepVersionRegexSpareTheirVersions() throws Exception {
    final var repo = this.createRepo(RepoType.HELM);
    this.publish(repo, "1.0.0", 90);
    this.publish(repo, "1.1.0-beta.1", 80);
    this.publish(repo, "1.1.0-rc.1", 70);
    this.publish(repo, "1.1.0", 60);
    this.publish(repo, "2.0.0-alpha.1", 50);
    this.publish(repo, "2.0.0", 40);
    final var rules = rules(1, 0, ".*-rc.*", true);
    this.enable(repo, rules);

    final var previewed = this.preview(repo, rules);
    this.run(repo);

    assertThat(previewed).containsExactly("1.1.0-beta.1");
    assertThat(this.storedVersions(repo))
        .containsExactlyInAnyOrder("1.0.0", "1.1.0-rc.1", "1.1.0", "2.0.0-alpha.1", "2.0.0");
    assertThat(this.indexVersions(repo)).doesNotContain("1.1.0-beta.1");
    assertThat(this.lastRun(repo))
        .containsEntry("status", "SUCCEEDED")
        .containsEntry("deletedVersions", 1);
  }
}
