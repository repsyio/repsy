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
package io.repsy.os.server.protocols.shared.retention.facades;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.os.generated.model.RetentionPolicyForm;
import io.repsy.os.generated.model.RetentionPreviewInfo;
import io.repsy.os.generated.model.RetentionPreviewItem;
import io.repsy.os.server.protocols.shared.retention.configs.RetentionProperties;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionCriteria;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.server.protocols.shared.retention.entities.RetentionPolicy;
import io.repsy.os.server.protocols.shared.retention.services.RetentionPolicyService;
import io.repsy.os.server.protocols.shared.retention.services.RetentionRunTxService;
import io.repsy.os.server.protocols.shared.retention.sources.RetentionVersionSource;
import io.repsy.os.server.protocols.shared.retention.utils.RetentionRuleUtils;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.utils.AuditCallerUtils;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.repo.mappers.RepoMapper;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.usage.dtos.UsageChangedInfo;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.IOException;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Runs the retention policies (RPS-2799): selects the versions a policy deletes and deletes them
 * one by one through the format's {@link RetentionVersionSource}, recording each in the run history
 * (RPS-2802). A version that fails is counted and the rest goes on. No ambient transaction: the run
 * window is taken before anything is deleted and every deletion commits on its own.
 */
@Slf4j
@Service
public class RetentionPolicyFacade {

  private final RetentionPolicyService policyService;
  private final RetentionRunTxService runTxService;
  private final RepoTxService repoTxService;
  private final RepoMapper repoMapper;
  private final UsageUpdateService usageUpdateService;
  private final RetentionProperties properties;
  private final Map<RepoType, RetentionVersionSource> sources;

  private final ReentrantLock passLock = new ReentrantLock();

  public RetentionPolicyFacade(
      final RetentionPolicyService policyService,
      final RetentionRunTxService runTxService,
      final RepoTxService repoTxService,
      final RepoMapper repoMapper,
      final UsageUpdateService usageUpdateService,
      final RetentionProperties properties,
      final List<RetentionVersionSource> sources) {

    this.policyService = policyService;
    this.runTxService = runTxService;
    this.repoTxService = repoTxService;
    this.repoMapper = repoMapper;
    this.usageUpdateService = usageUpdateService;
    this.properties = properties;
    this.sources = new EnumMap<>(RepoType.class);

    for (final var source : sources) {
      this.sources.put(source.repoType(), source);
    }
  }

  /** Fails with 400 {@code retentionPolicyUnsupported} for a type no source serves (Docker). */
  public void checkSupported(final RepoType type) {

    this.requireSource(type);
  }

  /** The versions the form's rules would delete from the repo now. Nothing is changed. */
  public RetentionPreviewInfo preview(final RepoInfo repoInfo, final RetentionPolicyForm form) {

    final var criteria = RetentionPolicyService.criteriaOf(form);
    final var source = this.requireSource(repoInfo.getType());
    final var selected = this.select(source, repoInfo, criteria, Instant.now());

    final var items =
        selected.stream()
            .map(
                v ->
                    new RetentionPreviewItem()
                        .packageName(v.packageName())
                        .version(v.version())
                        .createdAt(v.createdAt())
                        .size(v.size()))
            .toList();

    return new RetentionPreviewInfo()
        .versionCount(items.size())
        .totalBytes(
            selected.stream()
                .map(RetentionVersion::size)
                .filter(Objects::nonNull)
                .mapToLong(Long::longValue)
                .sum())
        .versions(items);
  }

  /** One scheduler pass: runs the policies that are due, then drops the expired run history. */
  public void runDuePolicies() {

    if (!this.passLock.tryLock()) {
      log.debug("A retention pass is already running, skipping this one");
      return;
    }

    try {
      final var now = RetentionPolicyService.now();

      for (final var policy :
          this.policyService.findDuePolicies(now, this.properties.batchSize())) {
        final var manual = policy.isRunRequested();

        if (this.policyService.claim(policy, now)) {
          AuditCallerUtils.runAsSystem(() -> this.runPolicy(policy, manual));
        }
      }

      final var purged =
          this.runTxService.purgeRunsStartedBefore(now.minus(this.properties.historyRetention()));

      if (purged > 0) {
        log.info("Deleted {} retention runs past the history retention", purged);
      }
    } finally {
      this.passLock.unlock();
    }
  }

  private void runPolicy(final RetentionPolicy policy, final boolean manual) {

    final UUID repoId = policy.getId();
    final var runId = this.runTxService.startRun(repoId, manual);
    String error = null;
    var repoName = repoId.toString();

    try {
      final var repoInfo =
          Objects.requireNonNull(
              this.repoMapper.toRepoInfo(this.repoTxService.requireRepo(repoId)));
      repoName = repoInfo.getName();
      final var source = this.requireSource(repoInfo.getType());
      final var selected =
          this.select(source, repoInfo, RetentionPolicyService.criteriaOf(policy), Instant.now());

      for (final var version : selected) {
        this.deleteVersion(source, repoInfo, runId, version);
      }
    } catch (final RuntimeException e) {
      log.error("The retention run of repository {} stopped", repoId, e);
      error = Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName());
    }

    final var status =
        this.runTxService.finishRun(runId, error, AuditActions.RETENTION_RUN_FINISH, repoName);
    log.info("Retention run {} of repository {} finished: {}", runId, repoId, status);
  }

  private void deleteVersion(
      final RetentionVersionSource source,
      final RepoInfo repoInfo,
      final UUID runId,
      final RetentionVersion version) {

    try {
      final var usages = source.deleteVersion(repoInfo, version);
      final var freedBytes = Math.max(0L, -usages.getDiskUsage());

      this.usageUpdateService.updateUsage(new UsageChangedInfo(repoInfo.getStorageKey(), usages));
      this.runTxService.recordDeleted(runId, version, freedBytes);
    } catch (final IOException | RuntimeException e) {
      log.warn(
          "Retention could not delete {} {} of repository {}",
          version.packageName(),
          version.version(),
          repoInfo.getName(),
          e);
      this.runTxService.recordFailed(runId);
    }
  }

  private List<RetentionVersion> select(
      final RetentionVersionSource source,
      final RepoInfo repoInfo,
      final RetentionCriteria criteria,
      final Instant now) {

    return RetentionRuleUtils.select(
        criteria, source.findVersions(repoInfo), now, this.properties.maxDeletionsPerRun());
  }

  private RetentionVersionSource requireSource(final RepoType type) {

    final var source = this.sources.get(type);

    if (source == null) {
      throw new BadRequestException(ProtocolErrorCodes.RETENTION_POLICY_UNSUPPORTED);
    }

    return source;
  }
}
