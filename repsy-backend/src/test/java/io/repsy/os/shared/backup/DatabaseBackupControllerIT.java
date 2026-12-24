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
package io.repsy.os.shared.backup;

import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.os.AbstractIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The panel routes of the database backup, with the backup off as in a plain install. */
@DisplayName("Database backup routes (RPS-2971)")
class DatabaseBackupControllerIT extends AbstractIT {

  private static final String ROOT = "/api/database-backups";
  private static final String RUN = ROOT + "/actions/run";

  @Test
  @DisplayName("an ADMIN sees that the backup is off, and cannot start one")
  void offForAdmin() throws Exception {
    this.mockMvc
        .perform(get(ROOT).header(AUTHORIZATION, this.adminBearerToken()).with(apiPort()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.running").value(false))
        .andExpect(jsonPath("$.dialect").value("postgresql"))
        .andExpect(jsonPath("$.backups").isEmpty());

    this.mockMvc
        .perform(post(RUN).header(AUTHORIZATION, this.adminBearerToken()).with(apiPort()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("databaseBackupDisabled"));
  }

  @Test
  @DisplayName("a USER is refused, and an anonymous caller is asked to sign in")
  void adminOnly() throws Exception {
    this.mockMvc
        .perform(get(ROOT).header(AUTHORIZATION, this.userBearerToken()).with(apiPort()))
        .andExpect(status().isForbidden());
    this.mockMvc
        .perform(post(RUN).header(AUTHORIZATION, this.userBearerToken()).with(apiPort()))
        .andExpect(status().isForbidden());
    this.mockMvc.perform(get(ROOT).with(apiPort())).andExpect(status().isUnauthorized());
  }
}
