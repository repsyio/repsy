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
package io.repsy.os.server.protocols.shared.audit.controllers;

import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.AuditAction;
import io.repsy.os.generated.model.AuditEventItem;
import io.repsy.os.server.protocols.shared.aop.config.RepoOperation;
import io.repsy.os.server.protocols.shared.audit.facades.AuditEventFacade;
import io.repsy.os.shared.audit.dtos.AuditActorType;
import io.repsy.os.shared.audit.dtos.AuditExportFormat;
import io.repsy.os.shared.audit.dtos.AuditOutcome;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.utils.MultiPortNames;
import io.repsy.protocols.shared.repo.dtos.Permission;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * The audit log of one repository (RPS-2848), by its id, so the events recorded under an earlier
 * name are included. Needs MANAGE, which only an ADMIN has in Repsy OS.
 */
@RestApiPort(MultiPortNames.PORT_API)
@RestController
@RequestMapping("/api/repos/{repoName}/audit-events")
@RequiredArgsConstructor
// {repoName} is resolved into RepoInfo by @RepoOperation (java:S6856); the filters are the query
// parameters of the spec, one each (java:S107).
@SuppressWarnings({"java:S6856", "java:S107"})
class RepoAuditEventController {

  private final AuditEventFacade facade;

  @GetMapping
  @RepoOperation(permission = Permission.MANAGE)
  public PagedModel<AuditEventItem> listRepoAuditEvents(
      final RepoInfo repoInfo,
      @RequestParam(required = false) final @Nullable String q,
      @RequestParam(name = "action", required = false) final @Nullable List<AuditAction> actions,
      @RequestParam(required = false) final @Nullable String actorName,
      @RequestParam(required = false) final @Nullable AuditActorType actorType,
      @RequestParam(required = false) final @Nullable AuditOutcome outcome,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          final @Nullable Instant from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          final @Nullable Instant to,
      @PageableDefault(sort = "createdAt", direction = Sort.Direction.DESC)
          final Pageable pageable) {

    return this.facade.list(
        AuditEventFacade.filterOf(
            q, actions, actorName, actorType, outcome, repoInfo.getId(), null, from, to),
        pageable);
  }

  @GetMapping("/export")
  @RepoOperation(permission = Permission.MANAGE)
  public ResponseEntity<StreamingResponseBody> exportRepoAuditEvents(
      final RepoInfo repoInfo,
      @RequestParam(required = false) final @Nullable AuditExportFormat format,
      @RequestParam(required = false) final @Nullable String q,
      @RequestParam(name = "action", required = false) final @Nullable List<AuditAction> actions,
      @RequestParam(required = false) final @Nullable String actorName,
      @RequestParam(required = false) final @Nullable AuditActorType actorType,
      @RequestParam(required = false) final @Nullable AuditOutcome outcome,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          final @Nullable Instant from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          final @Nullable Instant to) {

    return this.facade.export(
        AuditEventFacade.filterOf(
            q, actions, actorName, actorType, outcome, repoInfo.getId(), null, from, to),
        format);
  }
}
