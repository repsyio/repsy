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
package io.repsy.os.shared.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.os.AbstractIT;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The teams of the instance (RPS-2877): every signed-in user reads them, an ADMIN changes them, and
 * every change is in the audit log. The shapes are Repsy Cloud's organization teams (RPS-2873).
 */
@DisplayName("TeamController /api/teams/*")
class TeamIT extends AbstractIT {

  private ResultActions asAdmin(final MockHttpServletRequestBuilder request) throws Exception {
    return this.perform(request.header(AUTHORIZATION, this.adminBearerToken()));
  }

  private ResultActions asUser(final MockHttpServletRequestBuilder request) throws Exception {
    return this.perform(request.header(AUTHORIZATION, this.userBearerToken()));
  }

  private static MockHttpServletRequestBuilder json(
      final MockHttpServletRequestBuilder request, final String body) {
    return request.contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private String createTeam(final String name) throws Exception {
    return com.jayway.jsonpath.JsonPath.<String>read(
        this.asAdmin(json(post("/api/teams"), "{\"name\":\"%s\"}".formatted(name)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString(),
        "$.slug");
  }

  /** The actions recorded on a team, oldest first. */
  private List<String> auditActions(final String slug) {
    this.entityManager.flush();
    return this.entityManager
        .createQuery(
            "select e.action from AuditEvent e where e.targetType = 'team' and e.targetName = :n"
                + " order by e.createdAt, e.id",
            String.class)
        .setParameter("n", slug)
        .getResultList();
  }

  @Nested
  @DisplayName("teams")
  class Teams {

    @Test
    @DisplayName("an admin creates a team; its slug is the name in lower case with dashes")
    void createsATeam() throws Exception {
      final var name = "Platform " + randomTag();

      TeamIT.this
          .asAdmin(
              json(
                  post("/api/teams"),
                  "{\"name\":\"%s\",\"description\":\"Infra\"}".formatted(name)))
          .andExpect(status().isCreated())
          .andExpect(header().string("Location", "/api/teams/platform-" + randomTagOf(name)))
          .andExpect(jsonPath("$.name").value(name))
          .andExpect(jsonPath("$.description").value("Infra"))
          .andExpect(jsonPath("$.memberCount").value(0))
          .andExpect(jsonPath("$.repoCount").value(0));

      assertThat(TeamIT.this.auditActions("platform-" + randomTagOf(name)))
          .containsExactly("team.create");
    }

    @Test
    @DisplayName("a second team with the same slug is 409 teamExists")
    void refusesADuplicateSlug() throws Exception {
      final var slug = TeamIT.this.createTeam("Dup " + randomTag());

      TeamIT.this
          .asAdmin(json(post("/api/teams"), "{\"name\":\"%s\"}".formatted(slug.toUpperCase())))
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value("teamExists"));
    }

    @Test
    @DisplayName("a name that does not start with a letter or a digit is 400")
    void refusesABadName() throws Exception {
      TeamIT.this
          .asAdmin(json(post("/api/teams"), "{\"name\":\"-x\"}"))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("a user reads the teams but may not create, change or delete one")
    void userReadsOnly() throws Exception {
      final var slug = TeamIT.this.createTeam("Readers " + randomTag());

      TeamIT.this
          .asUser(get("/api/teams").param("size", "100"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.content[?(@.slug == '%s')]".formatted(slug)).exists());
      TeamIT.this.asUser(get("/api/teams/" + slug)).andExpect(status().isOk());
      TeamIT.this
          .asUser(json(post("/api/teams"), "{\"name\":\"nope\"}"))
          .andExpect(status().isForbidden());
      TeamIT.this
          .asUser(json(patch("/api/teams/" + slug), "{\"name\":\"nope\"}"))
          .andExpect(status().isForbidden());
      TeamIT.this.asUser(delete("/api/teams/" + slug)).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("an anonymous caller is 401")
    void anonymousIsRefused() throws Exception {
      TeamIT.this.perform(get("/api/teams")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("a rename moves the slug; a description change keeps it; delete ends the team")
    void updatesAndDeletes() throws Exception {
      final var slug = TeamIT.this.createTeam("Old " + randomTag());
      final var renamed = "new-" + slug.substring("old-".length());

      TeamIT.this
          .asAdmin(
              json(
                  patch("/api/teams/" + slug),
                  "{\"name\":\"New %s\"}".formatted(slug.substring("old-".length()))))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.slug").value(renamed));
      TeamIT.this
          .asAdmin(json(patch("/api/teams/" + renamed), "{\"description\":\"d\"}"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.slug").value(renamed))
          .andExpect(jsonPath("$.description").value("d"));
      TeamIT.this.asAdmin(get("/api/teams/" + slug)).andExpect(status().isNotFound());

      TeamIT.this.asAdmin(delete("/api/teams/" + renamed)).andExpect(status().isNoContent());

      TeamIT.this
          .asAdmin(get("/api/teams/" + renamed))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("teamNotFound"));
      assertThat(TeamIT.this.auditActions(slug)).containsExactly("team.create", "team.update");
      assertThat(TeamIT.this.auditActions(renamed)).containsExactly("team.update", "team.delete");
    }

    @Test
    @DisplayName("an unknown sort property is 400")
    void refusesAnUnknownSort() throws Exception {
      TeamIT.this
          .asUser(get("/api/teams").param("sort", "description,asc"))
          .andExpect(status().isBadRequest());
    }
  }

  @Nested
  @DisplayName("members")
  class Members {

    @Test
    @DisplayName("an admin adds a user once, lists and removes them")
    void addsListsAndRemoves() throws Exception {
      final var slug = TeamIT.this.createTeam("Members " + randomTag());
      final var username = uniqueUsername("member");
      TeamIT.this.createUser(username, UserRole.USER);
      final var member = "/api/teams/%s/members/%s".formatted(slug, username);

      TeamIT.this
          .asAdmin(put(member))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.username").value(username))
          .andExpect(jsonPath("$.addedAt").exists());
      TeamIT.this.asAdmin(put(member)).andExpect(status().isOk());
      TeamIT.this
          .asUser(get("/api/teams/%s/members".formatted(slug)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.content.length()").value(1))
          .andExpect(jsonPath("$.content[0].username").value(username));
      TeamIT.this.asAdmin(get("/api/teams/" + slug)).andExpect(jsonPath("$.memberCount").value(1));

      TeamIT.this.asUser(delete(member)).andExpect(status().isForbidden());
      TeamIT.this.asAdmin(delete(member)).andExpect(status().isNoContent());
      TeamIT.this
          .asAdmin(delete(member))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("teamMemberNotFound"));

      assertThat(TeamIT.this.auditActions(slug))
          .containsExactly("team.create", "team.member-add", "team.member-remove");
    }

    @Test
    @DisplayName("an unknown user is 404 userNotFound")
    void refusesAnUnknownUser() throws Exception {
      final var slug = TeamIT.this.createTeam("Ghosts " + randomTag());

      TeamIT.this
          .asAdmin(put("/api/teams/%s/members/%s".formatted(slug, uniqueUsername("ghost"))))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("userNotFound"));
    }
  }

  @Nested
  @DisplayName("repositories")
  class Repos {

    @Test
    @DisplayName("an admin grants, changes and revokes a permission on a repository")
    void grantsChangesAndRevokes() throws Exception {
      final var slug = TeamIT.this.createTeam("Grants " + randomTag());
      final var repo = TeamIT.this.seedRepo(RepoType.MAVEN, uniqueRepoName("team"));
      final var grant = "/api/teams/%s/repos/%s".formatted(slug, repo.getName());

      TeamIT.this
          .asAdmin(json(put(grant), "{\"permission\":\"WRITE\"}"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.repoName").value(repo.getName()))
          .andExpect(jsonPath("$.permission").value("WRITE"));
      TeamIT.this
          .asAdmin(json(put(grant), "{\"permission\":\"MANAGE\"}"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.permission").value("MANAGE"));
      TeamIT.this
          .asUser(get("/api/teams/%s/repos".formatted(slug)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.content.length()").value(1))
          .andExpect(jsonPath("$.content[0].permission").value("MANAGE"));

      TeamIT.this
          .asUser(json(put(grant), "{\"permission\":\"READ\"}"))
          .andExpect(status().isForbidden());
      TeamIT.this.asAdmin(delete(grant)).andExpect(status().isNoContent());
      TeamIT.this
          .asAdmin(delete(grant))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("teamGrantNotFound"));

      assertThat(TeamIT.this.auditActions(slug))
          .containsExactly("team.create", "team.repo-grant", "team.repo-grant", "team.repo-revoke");
    }

    @Test
    @DisplayName(
        "an admin sets, changes and takes away a permission on every repository (RPS-2916)")
    void grantsOnEveryRepository() throws Exception {
      final var slug = TeamIT.this.createTeam("Everything " + randomTag());
      final var all = "/api/teams/%s/all-repos".formatted(slug);

      TeamIT.this
          .asAdmin(json(put(all), "{\"permission\":\"READ\"}"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.allReposPermission").value("READ"));
      TeamIT.this.asAdmin(json(put(all), "{\"permission\":\"WRITE\"}")).andExpect(status().isOk());
      TeamIT.this
          .asUser(get("/api/teams/" + slug))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.allReposPermission").value("WRITE"));
      TeamIT.this
          .asUser(get("/api/teams").param("size", "100"))
          .andExpect(
              jsonPath("$.content[?(@.slug == '%s')].allReposPermission".formatted(slug))
                  .value("WRITE"));

      TeamIT.this
          .asUser(json(put(all), "{\"permission\":\"READ\"}"))
          .andExpect(status().isForbidden());
      TeamIT.this.asUser(delete(all)).andExpect(status().isForbidden());
      TeamIT.this.asAdmin(delete(all)).andExpect(status().isNoContent());
      TeamIT.this
          .asAdmin(get("/api/teams/" + slug))
          .andExpect(jsonPath("$.allReposPermission").doesNotExist());
      TeamIT.this
          .asAdmin(delete(all))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("teamGrantNotFound"));

      assertThat(TeamIT.this.auditActions(slug))
          .containsExactly(
              "team.create",
              "team.all-repos-grant",
              "team.all-repos-grant",
              "team.all-repos-revoke");
    }

    @Test
    @DisplayName("a grant on an unknown repository is 404 repoNotFound; a bad permission is 400")
    void refusesUnknownRepoAndBadPermission() throws Exception {
      final var slug = TeamIT.this.createTeam("Nowhere " + randomTag());

      TeamIT.this
          .asAdmin(
              json(
                  put("/api/teams/%s/repos/%s".formatted(slug, uniqueRepoName("none"))),
                  "{\"permission\":\"READ\"}"))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("repoNotFound"));
      final var repo = TeamIT.this.seedRepo(RepoType.NPM, uniqueRepoName("team"));
      TeamIT.this
          .asAdmin(
              json(
                  put("/api/teams/%s/repos/%s".formatted(slug, repo.getName())),
                  "{\"permission\":\"OWNER\"}"))
          .andExpect(status().isBadRequest());
    }
  }

  /** The tag part of a team name built as {@code "<Word> " + randomTag()}. */
  private static String randomTagOf(final String name) {
    return name.substring(name.indexOf(' ') + 1).toLowerCase(java.util.Locale.ROOT);
  }
}
