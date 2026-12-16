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
package io.repsy.os.shared.team.dtos;

import io.repsy.os.generated.model.TeamPermission;
import java.util.UUID;

/**
 * A grant one of a user's teams gives on one repository (RPS-2877). A team grant always reads; a
 * higher level carries the lower ones.
 *
 * @param userId the member
 * @param teamSlug the team that gives it
 * @param canWrite whether it writes
 * @param canManage whether it manages
 */
public record TeamGrant(UUID userId, String teamSlug, boolean canWrite, boolean canManage) {

  /** A team's permission on every repository as a grant (RPS-2916). */
  public TeamGrant(final UUID userId, final String teamSlug, final TeamPermission permission) {
    this(userId, teamSlug, permission != TeamPermission.READ, permission == TeamPermission.MANAGE);
  }
}
