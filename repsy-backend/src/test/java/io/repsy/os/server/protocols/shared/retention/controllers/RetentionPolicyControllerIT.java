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
package io.repsy.os.server.protocols.shared.retention.controllers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.shared.retention.services.RetentionPolicyFacade;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@DisplayName("The retention policy routes (RPS-2799, RPS-2802)")
class RetentionPolicyControllerIT extends AbstractIT {

  private static final String BASE = "/api/repos/%s/retention-policy";
  private static final String RULES =
      """
      {"cadence":"DAILY","packageRegex":"app-.*","keepVersionRegex":".*-lts","keepLastN":3,
       "keepDays":14,"prereleaseOnly":true}
      """;

  @Autowired private RetentionPolicyFacade retentionPolicyFacade;

  private Repo repo;

  @BeforeEach
  void setUp() {
    this.repo = this.seedRepo(RepoType.NPM, uniqueRepoName("retention"));
  }

  private String base() {
    return BASE.formatted(this.repo.getName());
  }

  private ResultActions call(final MockHttpServletRequestBuilder request) throws Exception {
    return this.perform(request.header(AUTHORIZATION, this.adminBearerToken()));
  }

  private ResultActions putJson(final String path, final String body) throws Exception {
    return this.call(put(path).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  private ResultActions enable(final boolean enabled) throws Exception {
    return this.call(
        patch(this.base() + "/status")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"enabled\":" + enabled + "}"));
  }

  @Test
  @DisplayName("a new policy is disabled and keeps everything by default")
  void newPolicyIsDisabledWithDefaults() throws Exception {
    this.call(get(this.base()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.cadence").value("WEEKLY"))
        .andExpect(jsonPath("$.packageRegex").value(".*"))
        .andExpect(jsonPath("$.keepLastN").value(10))
        .andExpect(jsonPath("$.keepDays").value(30))
        .andExpect(jsonPath("$.prereleaseOnly").value(false))
        .andExpect(jsonPath("$.nextRunAt").doesNotExist());
  }

  @Test
  @DisplayName("a Docker repository answers 400 retentionPolicyUnsupported")
  void dockerRepositoryIsUnsupported() throws Exception {
    final var docker = this.seedRepo(RepoType.DOCKER, uniqueRepoName("retention-docker"));

    final var body =
        this.call(get(BASE.formatted(docker.getName())))
            .andExpect(status().isBadRequest())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertProblem(body, "retentionPolicyUnsupported");
  }

  @Test
  @DisplayName("the rules of a disabled policy cannot be changed")
  void rulesOfADisabledPolicyCannotBeChanged() throws Exception {
    final var body =
        this.putJson(this.base(), RULES)
            .andExpect(status().isBadRequest())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertProblem(body, "retentionPolicyDisabled");
  }

  @Test
  @DisplayName("enabling makes the policy due and the rules of an enabled policy are saved")
  void enabledPolicySavesItsRules() throws Exception {
    this.enable(true)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(true))
        .andExpect(jsonPath("$.nextRunAt").exists());

    this.putJson(this.base(), RULES)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.cadence").value("DAILY"))
        .andExpect(jsonPath("$.packageRegex").value("app-.*"))
        .andExpect(jsonPath("$.keepVersionRegex").value(".*-lts"))
        .andExpect(jsonPath("$.keepLastN").value(3))
        .andExpect(jsonPath("$.keepDays").value(14))
        .andExpect(jsonPath("$.prereleaseOnly").value(true));

    this.call(get(this.base())).andExpect(jsonPath("$.keepLastN").value(3));
  }

  @Test
  @DisplayName("disabling clears the next run")
  void disablingClearsTheNextRun() throws Exception {
    this.enable(true).andExpect(status().isOk());

    this.enable(false)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.nextRunAt").doesNotExist());
  }

  @Test
  @DisplayName("a pattern RE2 cannot run is refused with 400 invalidRegex")
  void badPatternIsRefused() throws Exception {
    this.enable(true).andExpect(status().isOk());

    final var body =
        this.putJson(this.base(), RULES.replace("app-.*", "(?<=a)b"))
            .andExpect(status().isBadRequest())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertProblem(body, "invalidRegex");
  }

  @Test
  @DisplayName("keepLastN below 1 is a validation error")
  void keepLastNBelowOneIsRefused() throws Exception {
    this.enable(true).andExpect(status().isOk());

    final var body =
        this.putJson(this.base(), RULES.replace("\"keepLastN\":3", "\"keepLastN\":0"))
            .andExpect(status().isBadRequest())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertProblem(body, "validationError");
  }

  @Test
  @DisplayName("a disabled policy cannot be run")
  void disabledPolicyCannotBeRun() throws Exception {
    final var body =
        this.call(post(this.base() + "/actions/run"))
            .andExpect(status().isBadRequest())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertProblem(body, "retentionPolicyDisabled");
  }

  @Test
  @DisplayName("a requested run is accepted, runs on the next pass and is recorded as manual")
  void requestedRunIsRecordedAsManual() throws Exception {
    this.enable(true).andExpect(status().isOk());
    this.retentionPolicyFacade.runDuePolicies();

    this.call(post(this.base() + "/actions/run"))
        .andExpect(status().isAccepted())
        .andExpect(header().string("Location", this.base() + "/runs"));
    this.retentionPolicyFacade.runDuePolicies();

    this.call(get(this.base() + "/runs"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.totalElements").value(2))
        .andExpect(jsonPath("$.content[0].manual").value(true))
        .andExpect(jsonPath("$.content[0].status").value("SUCCEEDED"))
        .andExpect(jsonPath("$.content[0].deletedVersions").value(0))
        .andExpect(jsonPath("$.content[0].finishedAt").exists())
        .andExpect(jsonPath("$.content[1].manual").value(false));
  }

  @Test
  @DisplayName("a policy that is not due does not run")
  void policyThatIsNotDueDoesNotRun() throws Exception {
    this.enable(true).andExpect(status().isOk());
    this.retentionPolicyFacade.runDuePolicies();
    this.retentionPolicyFacade.runDuePolicies();

    this.call(get(this.base() + "/runs")).andExpect(jsonPath("$.page.totalElements").value(1));
    this.call(get(this.base())).andExpect(jsonPath("$.lastRunAt").exists());
  }

  @Test
  @DisplayName("the versions of an unknown run answer 404 itemNotFound")
  void versionsOfAnUnknownRunAreNotFound() throws Exception {
    final var body =
        this.call(get(this.base() + "/runs/" + UUID.randomUUID() + "/versions"))
            .andExpect(status().isNotFound())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertProblem(body, "itemNotFound");
  }

  @Test
  @DisplayName("the runs sort only by startedAt")
  void runsSortOnlyByStartedAt() throws Exception {
    final var body =
        this.call(get(this.base() + "/runs").param("sort", "status,asc"))
            .andExpect(status().isBadRequest())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertProblem(body, "validationError");
  }

  @Test
  @DisplayName("a preview of an empty repository selects nothing and changes nothing")
  void previewOfAnEmptyRepository() throws Exception {
    this.call(
            post(this.base() + "/actions/preview")
                .contentType(MediaType.APPLICATION_JSON)
                .content(RULES))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.versionCount").value(0))
        .andExpect(jsonPath("$.totalBytes").value(0))
        .andExpect(jsonPath("$.versions").isEmpty());

    this.call(get(this.base())).andExpect(jsonPath("$.enabled").value(false));
  }

  @Test
  @DisplayName("a user without the manage permission is refused")
  void userWithoutManageIsRefused() throws Exception {
    this.perform(get(this.base()).header(AUTHORIZATION, this.userBearerToken()))
        .andExpect(status().isForbidden());
  }
}
