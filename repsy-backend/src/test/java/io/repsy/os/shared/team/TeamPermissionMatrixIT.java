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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The effective permission of a user on a repository (RPS-2877): the highest of their own (every
 * user reads and writes, an ADMIN manages) and their teams' grants, on two protocols (npm and Helm,
 * whose deletes need MANAGE) and on the panel. A request that may manage gets past the
 * authorization and is answered by the handler (the package does not exist), exactly as an ADMIN's
 * is; one that may not is refused 401 before.
 */
@DisplayName("Team grants in the effective permission")
class TeamPermissionMatrixIT extends AbstractIT {

  private enum Grant {
    NONE,
    READ,
    WRITE,
    MANAGE
  }

  /** A protocol route that needs MANAGE, on a package that does not exist. */
  private enum ManageRoute {
    NPM_UNPUBLISH(RepoType.NPM, "/{repo}/left-pad/-rev/1-abc"),
    HELM_DELETE(RepoType.HELM, "/{repo}/api/charts/nginx/1.0.0");

    final RepoType type;
    final String path;

    ManageRoute(final RepoType type, final String path) {
      this.type = type;
      this.path = path;
    }
  }

  static Stream<Arguments> matrix() {
    return Stream.of(ManageRoute.values())
        .flatMap(route -> Stream.of(Grant.values()).map(grant -> Arguments.of(route, grant)));
  }

  private String createTeam() throws Exception {
    return JsonPath.read(
        this.perform(
                post("/api/teams")
                    .header(AUTHORIZATION, this.adminBearerToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"matrix %s\"}".formatted(randomTag())))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString(),
        "$.slug");
  }

  private void admin(final MockHttpServletRequestBuilder request) throws Exception {
    final var status =
        this.perform(request.header(AUTHORIZATION, this.adminBearerToken()))
            .andReturn()
            .getResponse()
            .getStatus();
    assertThat(status).as("admin %s", request).isLessThan(300);
  }

  /** A team with {@code user} in it and, unless {@code NONE}, {@code grant} on {@code repo}. */
  private String teamOf(final User user, final Repo repo, final Grant grant) throws Exception {
    final var slug = this.createTeam();
    this.admin(put("/api/teams/%s/members/%s".formatted(slug, user.getUsername())));
    if (grant != Grant.NONE) {
      this.admin(
          put("/api/teams/%s/repos/%s".formatted(slug, repo.getName()))
              .contentType(MediaType.APPLICATION_JSON)
              .content("{\"permission\":\"%s\"}".formatted(grant)));
    }
    return slug;
  }

  private int protocolStatus(final ManageRoute route, final Repo repo, final String credential)
      throws Exception {
    return this.mockMvc
        .perform(
            delete(route.path, repo.getName())
                .header(AUTHORIZATION, credential)
                .with(protocolPort()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  @ParameterizedTest(name = "{0} with a team grant of {1}")
  @MethodSource("matrix")
  @DisplayName("a USER manages over a protocol only through a MANAGE grant of a team")
  void protocolDeleteNeedsAManageGrant(final ManageRoute route, final Grant grant)
      throws Exception {
    final var repo = this.seedRepo(route.type, uniqueRepoName("tm"));
    final var other = this.seedRepo(route.type, uniqueRepoName("tm"));
    final var user = this.createUser(uniqueUsername("tm"), UserRole.USER);
    this.teamOf(user, repo, grant);
    final var basic = basicAuth(user.getUsername(), VALID_PASSWORD);

    final var adminStatus =
        this.protocolStatus(
            route,
            repo,
            basicAuth(
                this.createUser(uniqueUsername("tma"), UserRole.ADMIN).getUsername(),
                VALID_PASSWORD));
    final var userStatus = this.protocolStatus(route, repo, basic);

    assertThat(adminStatus).as("the admin is authorized").isNotEqualTo(401);
    if (grant == Grant.MANAGE) {
      assertThat(userStatus).as("a MANAGE grant authorizes like the role").isEqualTo(adminStatus);
    } else {
      assertThat(userStatus).as("no MANAGE grant, no delete").isEqualTo(401);
    }
    assertThat(this.protocolStatus(route, other, basic))
        .as("a grant reaches its own repository only")
        .isEqualTo(401);
  }

  @Test
  @DisplayName("a revoked grant or a deleted team takes the permission away again")
  void revokeAndDeleteEndTheGrant() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("tm"));
    final var user = this.createUser(uniqueUsername("tm"), UserRole.USER);
    final var basic = basicAuth(user.getUsername(), VALID_PASSWORD);
    final var slug = this.teamOf(user, repo, Grant.MANAGE);

    assertThat(this.protocolStatus(ManageRoute.NPM_UNPUBLISH, repo, basic)).isNotEqualTo(401);

    this.admin(delete("/api/teams/%s/repos/%s".formatted(slug, repo.getName())));
    assertThat(this.protocolStatus(ManageRoute.NPM_UNPUBLISH, repo, basic)).isEqualTo(401);

    final var second = this.teamOf(user, repo, Grant.MANAGE);
    assertThat(this.protocolStatus(ManageRoute.NPM_UNPUBLISH, repo, basic)).isNotEqualTo(401);

    this.admin(delete("/api/teams/" + second));
    assertThat(this.protocolStatus(ManageRoute.NPM_UNPUBLISH, repo, basic)).isEqualTo(401);
  }

  @Test
  @DisplayName("on the panel a MANAGE grant opens the repository's MANAGE routes to a USER")
  void panelManageRoutesFollowTheGrant() throws Exception {
    final var repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("tm"));
    final var user = this.createUser(uniqueUsername("tm"), UserRole.USER);
    final var bearer = this.bearerTokenFor(user);
    final var users = get("/api/repos/{repo}/users", repo.getName()).param("size", "100");

    this.perform(get("/api/repos/{repo}/permissions", repo.getName()).header(AUTHORIZATION, bearer))
        .andExpect(jsonPath("$.canManage").value(false));
    this.perform(users.header(AUTHORIZATION, bearer)).andExpect(status().isForbidden());

    final var slug = this.teamOf(user, repo, Grant.MANAGE);

    this.perform(get("/api/repos/{repo}/permissions", repo.getName()).header(AUTHORIZATION, bearer))
        .andExpect(jsonPath("$.canManage").value(true));
    this.perform(
            get("/api/repos/{repo}/users", repo.getName())
                .param("q", user.getUsername())
                .header(AUTHORIZATION, bearer))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].username").value(user.getUsername()))
        .andExpect(jsonPath("$.content[0].role").value("USER"))
        .andExpect(jsonPath("$.content[0].canManage").value(true))
        .andExpect(jsonPath("$.content[0].permissionSource").value("TEAM"))
        .andExpect(jsonPath("$.content[0].team").value(slug));
  }

  @Test
  @DisplayName("the users list names the role as the source when no team raises it")
  void usersListShowsTheDirectSource() throws Exception {
    final var repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("tm"));
    final var user = this.createUser(uniqueUsername("tm"), UserRole.USER);
    this.teamOf(user, repo, Grant.WRITE);
    final var admin = this.createUser(uniqueUsername("tma"), UserRole.ADMIN);

    this.perform(
            get("/api/repos/{repo}/users", repo.getName())
                .param("q", user.getUsername())
                .header(AUTHORIZATION, this.adminBearerToken()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].canWrite").value(true))
        .andExpect(jsonPath("$.content[0].canManage").value(false))
        .andExpect(jsonPath("$.content[0].permissionSource").value("DIRECT"))
        .andExpect(jsonPath("$.content[0].team").doesNotExist());
    this.perform(
            get("/api/repos/{repo}/users", repo.getName())
                .param("q", admin.getUsername())
                .header(AUTHORIZATION, this.adminBearerToken()))
        .andExpect(jsonPath("$.content[0].role").value("ADMIN"))
        .andExpect(jsonPath("$.content[0].canManage").value(true))
        .andExpect(jsonPath("$.content[0].permissionSource").value("DIRECT"));
  }

  @Test
  @DisplayName(
      "a team's MANAGE on every repository reaches one created later, and revoking it ends it"
          + " (RPS-2916)")
  void allReposGrantReachesNewRepositories() throws Exception {
    final var user = this.createUser(uniqueUsername("tm"), UserRole.USER);
    final var basic = basicAuth(user.getUsername(), VALID_PASSWORD);
    final var bearer = this.bearerTokenFor(user);
    final var slug = this.createTeam();
    this.admin(put("/api/teams/%s/members/%s".formatted(slug, user.getUsername())));
    this.admin(
        put("/api/teams/%s/all-repos".formatted(slug))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"permission\":\"MANAGE\"}"));

    final var later = this.seedRepo(RepoType.NPM, uniqueRepoName("tm"));
    assertThat(this.protocolStatus(ManageRoute.NPM_UNPUBLISH, later, basic)).isNotEqualTo(401);
    this.perform(
            get("/api/repos/{repo}/users", later.getName())
                .param("q", user.getUsername())
                .header(AUTHORIZATION, bearer))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].canManage").value(true))
        .andExpect(jsonPath("$.content[0].permissionSource").value("TEAM"))
        .andExpect(jsonPath("$.content[0].team").value(slug));

    this.admin(delete("/api/teams/%s/all-repos".formatted(slug)));
    assertThat(this.protocolStatus(ManageRoute.NPM_UNPUBLISH, later, basic)).isEqualTo(401);
  }
}
