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
package io.repsy.os.shared.audit.listeners;

import io.repsy.core.events.ArtifactVersionDeletedEvent;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.audit.utils.AuditCallerUtils;
import io.repsy.protocols.shared.constants.ProtocolAuditActions;
import io.repsy.protocols.shared.dtos.ProtocolAuditEvent;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Records the versions and Docker tags a request deleted (RPS-2847), from the {@link
 * ArtifactVersionDeletedEvent} every delete path publishes: the panel's deletes of every format,
 * and the Docker and Maven protocol deletes. It runs in the delete's own transaction, so a delete
 * that rolls back records nothing.
 *
 * <p>A version a retention or cleanup run deletes ({@link AuditCallerUtils#runAsSystem}) is not
 * recorded one by one: the run records one event for the whole run ({@code retention-run.finish},
 * {@code cleanup-run.finish}), so it is not recorded one by one. The protocol deletes that publish
 * no such event (npm unpublish, Helm) leave their event on the request's context instead.
 */
@Component
@RequiredArgsConstructor
public class AuditArtifactListener {

  private final AuditEventService auditEventService;

  @EventListener
  public void onArtifactVersionDeleted(final ArtifactVersionDeletedEvent event) {

    if (AuditCallerUtils.isSystemRun()) {
      return;
    }

    final var action =
        RepoType.DOCKER.name().equals(event.repoType())
            ? ProtocolAuditActions.DOCKER_TAG_DELETE
            : ProtocolAuditActions.PACKAGE_VERSION_DELETE;
    final var deleted =
        ProtocolAuditEvent.onVersion(action, event.artifactName(), event.artifactVersion());

    this.auditEventService.record(
        action,
        AuditTarget.inRepo(
            deleted.targetType(), deleted.targetName(), event.repoId(), event.repoName()),
        deleted.details());
  }
}
