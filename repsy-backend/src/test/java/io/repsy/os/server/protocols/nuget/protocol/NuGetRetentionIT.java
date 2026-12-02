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
package io.repsy.os.server.protocols.nuget.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.server.protocols.shared.AbstractRetentionSourceIT;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockPart;

@DisplayName("The retention policy of a NuGet repo (RPS-2800)")
class NuGetRetentionIT extends AbstractRetentionSourceIT {

  private static final String PUSH_PATH = "/{repo}/v3/package";

  private static byte[] nupkg(final String id, final String version) {
    final var nuspec =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://schemas.microsoft.com/packaging/2013/05/nuspec.xsd">
          <metadata>
            <id>%s</id>
            <version>%s</version>
            <authors>Repsy</authors>
            <description>retention fixture</description>
          </metadata>
        </package>
        """
            .formatted(id, version);
    final var out = new ByteArrayOutputStream();

    try (final var zip = new ZipOutputStream(out)) {
      add(zip, "[Content_Types].xml", "<Types/>");
      add(zip, "_rels/.rels", "<Relationships/>");
      add(zip, id + ".nuspec", nuspec);
      add(zip, "lib/net8.0/" + id + ".dll", "MZ retention fixture " + version);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }

    return out.toByteArray();
  }

  private static void add(final ZipOutputStream zip, final String name, final String content)
      throws IOException {
    zip.putNextEntry(FixtureZipEntry.named(name));
    zip.write(content.getBytes(StandardCharsets.UTF_8));
    zip.closeEntry();
  }

  /** Pushes the version and dates it {@code days} days back. */
  private void publish(final Repo repo, final String id, final String version, final int days)
      throws Exception {
    this.mockMvc
        .perform(
            multipart(HttpMethod.PUT, PUSH_PATH, repo.getName())
                .part(new MockPart("package", "package.nupkg", nupkg(id, version)))
                .header(AUTHORIZATION, this.protocolToken)
                .with(protocolPort()))
        .andExpect(status().isCreated());
    this.jdbcTemplate.update(
        """
        update nuget_package_version v set created_at = ? from nuget_package p
          where p.id = v.package_id and p.repo_id = ? and v.version = ?""",
        daysAgo(days),
        repo.getId(),
        version);
  }

  private List<String> storedVersions(final Repo repo) {
    return this.jdbcTemplate.queryForList(
        """
        select v.version from nuget_package_version v join nuget_package p on p.id = v.package_id
          where p.repo_id = ?""",
        String.class,
        repo.getId());
  }

  /** The versions the flat container lists for the package. */
  private List<String> flatContainerVersions(final Repo repo, final String id) throws Exception {
    final var body =
        this.mockMvc
            .perform(
                get(
                        "/{repo}/v3/package/{id}/index.json",
                        repo.getName(),
                        id.toLowerCase(Locale.ROOT))
                    .with(protocolPort()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    return JsonPath.read(body, "$.versions");
  }

  private static String packageId() {
    return "Repsy.Retention" + randomTag();
  }

  @Test
  @DisplayName("keepLastN and keepDays delete the old versions; the run, index and usage show it")
  void keepLastNAndKeepDaysDeleteTheOldVersions() throws Exception {
    final var repo = this.createRepo(RepoType.NUGET);
    final var id = packageId();
    this.publish(repo, id, "1.0.0", 90);
    this.publish(repo, id, "1.1.0", 60);
    this.publish(repo, id, "1.2.0", 10);
    this.publish(repo, id, "1.3.0", 5);
    this.publish(repo, id, "2.0.0", 0);
    final var usageBefore = this.settledDiskUsage(repo);
    final var rules = rules(2, 30, null, false);
    this.enable(repo, rules);

    final var previewed = this.preview(repo, rules);
    this.run(repo);

    assertThat(previewed).containsExactly("1.0.0", "1.1.0");
    assertThat(this.storedVersions(repo)).containsExactlyInAnyOrder("1.2.0", "1.3.0", "2.0.0");
    assertThat(this.flatContainerVersions(repo, id))
        .containsExactlyInAnyOrder("1.2.0", "1.3.0", "2.0.0");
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
    final var repo = this.createRepo(RepoType.NUGET);
    final var id = packageId();
    this.publish(repo, id, "1.0.0", 90);
    this.publish(repo, id, "1.1.0-beta.1", 80);
    this.publish(repo, id, "1.1.0-rc.1", 70);
    this.publish(repo, id, "1.1.0", 60);
    this.publish(repo, id, "2.0.0-alpha.1", 50);
    this.publish(repo, id, "2.0.0", 40);
    final var rules = rules(1, 0, ".*-rc.*", true);
    this.enable(repo, rules);

    final var previewed = this.preview(repo, rules);
    this.run(repo);

    assertThat(previewed).containsExactly("1.1.0-beta.1");
    assertThat(this.storedVersions(repo))
        .containsExactlyInAnyOrder("1.0.0", "1.1.0-rc.1", "1.1.0", "2.0.0-alpha.1", "2.0.0");
    assertThat(this.flatContainerVersions(repo, id)).doesNotContain("1.1.0-beta.1");
    assertThat(this.lastRun(repo))
        .containsEntry("status", "SUCCEEDED")
        .containsEntry("deletedVersions", 1);
  }
}
