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

import io.repsy.core.web.http.ResponseEntities;
import io.repsy.core.web.paging.SortValidator;
import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.RetentionPolicyForm;
import io.repsy.os.generated.model.RetentionPolicyItem;
import io.repsy.os.generated.model.RetentionPolicyStatusForm;
import io.repsy.os.generated.model.RetentionPreviewInfo;
import io.repsy.os.generated.model.RetentionRunItem;
import io.repsy.os.generated.model.RetentionRunVersionItem;
import io.repsy.os.server.protocols.shared.aop.config.RepoOperation;
import io.repsy.os.server.protocols.shared.retention.services.RetentionPolicyFacade;
import io.repsy.os.server.protocols.shared.retention.services.RetentionPolicyService;
import io.repsy.os.server.protocols.shared.retention.services.RetentionRunTxService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.utils.MultiPortNames;
import io.repsy.protocols.shared.repo.dtos.Permission;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The retention policy of a repo (RPS-2799, RPS-2802): every format but Docker, which has its
 * cleanup policy. The same routes as Repsy Cloud's, without {@code {repoOwner}}.
 */
@RestApiPort(MultiPortNames.PORT_API)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/repos/{repoName}/retention-policy")
@SuppressWarnings("java:S6856")
public class RetentionPolicyController {

  private static final Set<String> RUN_SORT_PROPERTIES = Set.of("startedAt");
  private static final Set<String> RUN_VERSION_SORT_PROPERTIES = Set.of("deletedAt");

  private final RetentionPolicyService policyService;
  private final RetentionRunTxService runTxService;
  private final RetentionPolicyFacade policyFacade;

  @GetMapping
  @RepoOperation(permission = Permission.MANAGE)
  public RetentionPolicyItem get(final RepoInfo repoInfo) {

    this.policyFacade.checkSupported(repoInfo.getType());

    return this.policyService.getPolicy(repoInfo.getStorageKey());
  }

  @PutMapping
  @RepoOperation(permission = Permission.MANAGE)
  public RetentionPolicyItem update(
      final RepoInfo repoInfo, @Valid @RequestBody final RetentionPolicyForm form) {

    this.policyFacade.checkSupported(repoInfo.getType());

    return this.policyService.updatePolicy(repoInfo.getStorageKey(), form);
  }

  @PatchMapping("/status")
  @RepoOperation(permission = Permission.MANAGE)
  public RetentionPolicyItem patchStatus(
      final RepoInfo repoInfo, @Valid @RequestBody final RetentionPolicyStatusForm form) {

    this.policyFacade.checkSupported(repoInfo.getType());

    return this.policyService.updateStatus(
        repoInfo.getStorageKey(), Boolean.TRUE.equals(form.getEnabled()));
  }

  @PostMapping("/actions/run")
  @RepoOperation(permission = Permission.MANAGE)
  public ResponseEntity<Void> run(final RepoInfo repoInfo) {

    this.policyFacade.checkSupported(repoInfo.getType());
    this.policyService.requestRun(repoInfo.getStorageKey());

    return ResponseEntities.accepted(
        URI.create("/api/repos/" + repoInfo.getName() + "/retention-policy/runs"));
  }

  @PostMapping("/actions/preview")
  @RepoOperation(permission = Permission.MANAGE)
  public RetentionPreviewInfo preview(
      final RepoInfo repoInfo, @Valid @RequestBody final RetentionPolicyForm form) {

    return this.policyFacade.preview(repoInfo, form);
  }

  @GetMapping("/runs")
  @RepoOperation(permission = Permission.MANAGE)
  public PagedModel<RetentionRunItem> listRuns(
      final RepoInfo repoInfo,
      @PageableDefault(sort = "startedAt", direction = Sort.Direction.DESC)
          final Pageable pageable) {

    this.policyFacade.checkSupported(repoInfo.getType());
    SortValidator.requireSortableBy(pageable, RUN_SORT_PROPERTIES);

    return new PagedModel<>(this.runTxService.findRuns(repoInfo.getStorageKey(), pageable));
  }

  @GetMapping("/runs/{runId}/versions")
  @RepoOperation(permission = Permission.MANAGE)
  public PagedModel<RetentionRunVersionItem> listRunVersions(
      final RepoInfo repoInfo,
      @PathVariable final UUID runId,
      @PageableDefault(sort = "deletedAt", direction = Sort.Direction.ASC)
          final Pageable pageable) {

    this.policyFacade.checkSupported(repoInfo.getType());
    SortValidator.requireSortableBy(pageable, RUN_VERSION_SORT_PROPERTIES);

    return new PagedModel<>(
        this.runTxService.findRunVersions(repoInfo.getStorageKey(), runId, pageable));
  }
}
