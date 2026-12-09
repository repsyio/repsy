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

import static org.springframework.http.HttpHeaders.AUTHORIZATION;

import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.AuditAction;
import io.repsy.os.generated.model.AuditEventItem;
import io.repsy.os.server.protocols.shared.audit.facades.AuditEventFacade;
import io.repsy.os.shared.audit.dtos.AuditActorType;
import io.repsy.os.shared.audit.dtos.AuditExportFormat;
import io.repsy.os.shared.audit.dtos.AuditOutcome;
import io.repsy.os.shared.auth.PanelAuthHelper;
import io.repsy.os.shared.token.dtos.TokenScope;
import io.repsy.os.shared.utils.MultiPortNames;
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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * The audit log of the instance (RPS-2848), read only: an ADMIN's login, or a personal access token
 * with {@code repo:manage} whose owner is an ADMIN.
 */
@RestApiPort(MultiPortNames.PORT_API)
@RestController
@RequestMapping("/api/audit-events")
@RequiredArgsConstructor
// The filters are the query parameters of the spec, one each (java:S107).
@SuppressWarnings("java:S107")
class AuditEventController {

  private final PanelAuthHelper panelAuthHelper;
  private final AuditEventFacade facade;

  @GetMapping
  public PagedModel<AuditEventItem> listAuditEvents(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @RequestParam(required = false) final @Nullable String q,
      @RequestParam(name = "action", required = false) final @Nullable List<AuditAction> actions,
      @RequestParam(required = false) final @Nullable String actorName,
      @RequestParam(required = false) final @Nullable AuditActorType actorType,
      @RequestParam(required = false) final @Nullable AuditOutcome outcome,
      @RequestParam(required = false) final @Nullable String repoName,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          final @Nullable Instant from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          final @Nullable Instant to,
      @PageableDefault(sort = "createdAt", direction = Sort.Direction.DESC)
          final Pageable pageable) {

    this.requireAdmin(authHeader);

    return this.facade.list(
        AuditEventFacade.filterOf(
            q, actions, actorName, actorType, outcome, null, repoName, from, to),
        pageable);
  }

  @GetMapping("/export")
  public ResponseEntity<StreamingResponseBody> exportAuditEvents(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @RequestParam(required = false) final @Nullable AuditExportFormat format,
      @RequestParam(required = false) final @Nullable String q,
      @RequestParam(name = "action", required = false) final @Nullable List<AuditAction> actions,
      @RequestParam(required = false) final @Nullable String actorName,
      @RequestParam(required = false) final @Nullable AuditActorType actorType,
      @RequestParam(required = false) final @Nullable AuditOutcome outcome,
      @RequestParam(required = false) final @Nullable String repoName,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          final @Nullable Instant from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          final @Nullable Instant to) {

    this.requireAdmin(authHeader);

    return this.facade.export(
        AuditEventFacade.filterOf(
            q, actions, actorName, actorType, outcome, null, repoName, from, to),
        format);
  }

  private void requireAdmin(final String authHeader) {
    this.panelAuthHelper.requireAdmin(
        this.panelAuthHelper.authenticateWithScope(authHeader, TokenScope.REPO_MANAGE));
  }
}
