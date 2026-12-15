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
package io.repsy.os.server.protocols.shared.controllers;

import static io.repsy.protocols.shared.repo.dtos.Permission.MANAGE;

import io.repsy.core.web.paging.SortValidator;
import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.RepoUserListItem;
import io.repsy.os.server.protocols.shared.aop.config.RepoOperation;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.team.services.TeamGrantService;
import io.repsy.os.shared.utils.MultiPortNames;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The users of a repository and where their permission comes from (RPS-2877): their role or a team.
 * For those who manage the repository.
 */
@RestApiPort(MultiPortNames.PORT_API)
@RestController
@RequiredArgsConstructor
@SuppressWarnings("java:S6856")
public class RepoUserController {

  private static final Set<String> SORT_PROPERTIES = Set.of("createdAt", "username");

  private final TeamGrantService teamGrantService;

  @GetMapping("/api/repos/{repoName}/users")
  @RepoOperation(permission = MANAGE)
  public PagedModel<RepoUserListItem> listRepoUsers(
      @RequestParam(name = "q", required = false, defaultValue = "") final String search,
      @PageableDefault(sort = "username") final Pageable pageable,
      final RepoInfo repoInfo) {

    SortValidator.requireSortableBy(pageable, SORT_PROPERTIES);

    return new PagedModel<>(
        this.teamGrantService.listRepoUsers(repoInfo.getId(), search, pageable));
  }
}
