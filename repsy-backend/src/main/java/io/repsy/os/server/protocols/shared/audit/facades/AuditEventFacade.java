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
package io.repsy.os.server.protocols.shared.audit.facades;

import io.repsy.core.web.paging.SortValidator;
import io.repsy.os.generated.model.AuditAction;
import io.repsy.os.generated.model.AuditEventItem;
import io.repsy.os.shared.audit.dtos.AuditActorType;
import io.repsy.os.shared.audit.dtos.AuditEventFilter;
import io.repsy.os.shared.audit.dtos.AuditExportFormat;
import io.repsy.os.shared.audit.dtos.AuditOutcome;
import io.repsy.os.shared.audit.mappers.AuditEventMapper;
import io.repsy.os.shared.audit.services.AuditEventExportService;
import io.repsy.os.shared.audit.services.AuditEventQueryService;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PagedModel;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** The list and export answers the two audit log controllers share (RPS-2848). */
@Component
@RequiredArgsConstructor
public class AuditEventFacade {

  private static final Set<String> SORT_PROPERTIES =
      Set.of("createdAt", "action", "actorName", "repoName");

  private final AuditEventQueryService queryService;
  private final AuditEventExportService exportService;
  private final AuditEventMapper mapper;

  public static AuditEventFilter filterOf(
      final @Nullable String q,
      final @Nullable List<AuditAction> actions,
      final @Nullable String actorName,
      final @Nullable AuditActorType actorType,
      final @Nullable AuditOutcome outcome,
      final @Nullable UUID repoId,
      final @Nullable String repoName,
      final @Nullable Instant from,
      final @Nullable Instant to) {

    final var codes =
        actions == null ? List.<String>of() : actions.stream().map(AuditAction::getValue).toList();

    return new AuditEventFilter(
        q, codes, actorName, actorType, outcome, repoId, repoName, from, to);
  }

  public PagedModel<AuditEventItem> list(final AuditEventFilter filter, final Pageable pageable) {
    SortValidator.requireSortableBy(pageable, SORT_PROPERTIES);

    return new PagedModel<>(
        this.queryService.findEvents(filter, pageable).map(this.mapper::toItem));
  }

  public ResponseEntity<StreamingResponseBody> export(
      final AuditEventFilter filter, final @Nullable AuditExportFormat format) {

    final var chosen = format == null ? AuditExportFormat.CSV : format;
    final var bounded = this.exportService.prepare(filter);
    final var disposition =
        ContentDisposition.attachment().filename("audit-events." + chosen.getValue()).build();

    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(chosen.getMediaType()))
        .cacheControl(CacheControl.noStore())
        .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
        .body(out -> this.exportService.write(bounded, chosen, out));
  }
}
