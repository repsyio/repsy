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
package io.repsy.os.server.protocols.docker.shared.cleanup.services;

import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.os.server.protocols.docker.shared.cleanup.dtos.CleanupRunPlan;
import io.repsy.os.server.protocols.docker.shared.cleanup.dtos.TagDeletionInfo;
import io.repsy.os.server.protocols.docker.shared.layer.dtos.OrphanLayerInfo;
import io.repsy.os.server.protocols.docker.shared.layer.services.OrphanLayerService;
import io.repsy.os.server.protocols.docker.shared.tag.services.TagDeleter;
import io.repsy.os.server.protocols.docker.shared.tag.services.UntaggedManifestCleanupService;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.server.protocols.shared.retention.services.RetentionRunTxService;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.utils.AuditCallerUtils;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.usage.dtos.UsageChangedInfo;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Runs the cleanup policies that are due: deletes the tags they select, then the untagged manifests
 * those tags left behind and the layers only they used. A failure on one tag or repo is logged and
 * the rest goes on.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CleanupPolicyFacade {

  private final CleanupPolicyService cleanupPolicyService;
  private final TagDeleter tagDeleter;
  private final UntaggedManifestCleanupService untaggedManifestCleanupService;
  private final OrphanLayerService orphanLayerService;
  private final UsageUpdateService usageUpdateService;
  private final RetentionRunTxService runTxService;

  // No ambient transaction: processCleanup() commits the new run windows before any tag goes, and
  // every deletion below has its own transaction.
  public void executeCleanup() {

    final var plans = this.cleanupPolicyService.processCleanup();
    log.info("Processing {} due cleanup policies", plans.size());

    for (final var plan : plans) {
      AuditCallerUtils.runAsSystem(() -> this.run(plan));
    }
  }

  /**
   * Runs one policy and records it in the run history (RPS-2808): every tag it deleted, then the
   * bytes of the manifests and layers those tags left behind.
   */
  private void run(final CleanupRunPlan plan) {

    final var repoInfo = plan.repoInfo();
    final var runId = this.runTxService.startRun(repoInfo.getStorageKey(), plan.manual());
    String error = null;

    try {
      // How long each cleaned image's manifests have to be untagged before they go.
      final var keepDaysByImage = new LinkedHashMap<String, Integer>();

      for (final var info : plan.deletions()) {
        if (this.deleteTag(runId, info)) {
          keepDaysByImage.merge(info.imageName(), info.keepDays(), Math::min);
        }
      }

      if (!keepDaysByImage.isEmpty()) {
        this.runTxService.addFreedBytes(
            runId, this.releaseUntaggedManifests(repoInfo, keepDaysByImage));
      }
    } catch (final RuntimeException e) {
      log.error("The cleanup run of repository '{}' stopped", repoInfo.getName(), e);
      error = Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName());
    }

    this.runTxService.finishRun(runId, error, AuditActions.CLEANUP_RUN_FINISH, repoInfo.getName());
  }

  private boolean deleteTag(final UUID runId, final TagDeletionInfo info) {

    try {
      this.tagDeleter.deleteTag(info.repoInfo(), info.imageName(), info.tagName());
      // A tag frees nothing by itself (its manifest stays until released below).
      this.runTxService.recordDeleted(
          runId,
          RetentionVersion.of(info.imageName(), info.tagName(), Instant.now(), false, false, null),
          0L);
      return true;
    } catch (final RuntimeException e) {
      log.error(
          "Failed to delete tag '{}' of image '{}' in repository '{}'",
          info.tagName(),
          info.imageName(),
          info.repoInfo().getName(),
          e);
      this.runTxService.recordFailed(runId);
      return false;
    }
  }

  /**
   * A tag delete frees nothing: the manifest the tag pointed at stays, untagged and pullable by its
   * digest (RPS-1216). The policy exists to give the space back, so the manifests of the images it
   * just cleaned that no tag reaches, and have not for the policy's retention, are deleted now with
   * their files, and the layers only they used are swept. A manifest younger than the retention is
   * left alone, so a digest-pushed manifest of a push still running is never taken.
   */
  private long releaseUntaggedManifests(
      final RepoInfo repoInfo, final Map<String, Integer> keepDaysByImage) {

    var freedBytes = 0L;

    for (final var entry : keepDaysByImage.entrySet()) {
      try {
        final var olderThan = Instant.now().minus(Duration.ofDays(entry.getValue()));

        freedBytes +=
            this.untaggedManifestCleanupService
                .deleteUntagged(repoInfo, entry.getKey(), olderThan)
                .freedBytes();
      } catch (final RuntimeException e) {
        log.error(
            "Failed to delete the untagged manifests of image '{}' in repository '{}'",
            entry.getKey(),
            repoInfo.getName(),
            e);
      }
    }

    if (freedBytes > 0) {
      this.usageUpdateService.updateUsage(
          new UsageChangedInfo(
              repoInfo.getStorageKey(), BaseUsages.builder().diskUsage(-1L * freedBytes).build()));
    }

    var layerBytes = 0L;

    try {
      final var orphans = this.orphanLayerService.deleteOrphanLayers(repoInfo);
      layerBytes = orphans.stream().mapToLong(OrphanLayerInfo::size).sum();

      log.info(
          "Cleanup policy of repository '{}': {} orphan layers scheduled for deletion ({} bytes)",
          repoInfo.getName(),
          orphans.size(),
          layerBytes);
    } catch (final RuntimeException e) {
      log.error("Failed to sweep the orphan layers of repository '{}'", repoInfo.getName(), e);
    }

    return freedBytes + layerBytes;
  }
}
