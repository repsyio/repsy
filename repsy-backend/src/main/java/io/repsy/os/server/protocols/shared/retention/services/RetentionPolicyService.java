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
package io.repsy.os.server.protocols.shared.retention.services;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.os.generated.model.RetentionPolicyForm;
import io.repsy.os.generated.model.RetentionPolicyItem;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionCriteria;
import io.repsy.os.server.protocols.shared.retention.entities.RetentionCadence;
import io.repsy.os.server.protocols.shared.retention.entities.RetentionPolicy;
import io.repsy.os.server.protocols.shared.retention.repositories.RetentionPolicyRepository;
import io.repsy.os.server.protocols.shared.retention.utils.RetentionRuleUtils;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The retention policy rows of the repos (RPS-2799): read, change, enable and take for a run. */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class RetentionPolicyService {

  static final int DEFAULT_KEEP_LAST_N = 10;
  static final int DEFAULT_KEEP_DAYS = 30;

  private final RetentionPolicyRepository policyRepository;
  private final RepoTxService repoTxService;

  /** Reads the policy; a disabled default one is created the first time. */
  @Transactional
  public RetentionPolicyItem getPolicy(final UUID repoId) {

    return toItem(this.requirePolicy(repoId));
  }

  @Transactional
  public RetentionPolicyItem updatePolicy(final UUID repoId, final RetentionPolicyForm form) {

    final var policy = this.requirePolicy(repoId);

    if (!policy.isEnabled()) {
      throw new BadRequestException(ProtocolErrorCodes.RETENTION_POLICY_DISABLED);
    }

    // Refused now, not when the policy runs: a bad pattern would otherwise fail every run.
    final var criteria = criteriaOf(form);

    policy.setCadence(RetentionCadence.valueOf(form.getCadence().name()));
    policy.setPackageRegex(criteria.packageRegex());
    policy.setKeepVersionRegex(criteria.keepVersionRegex());
    policy.setKeepLastN(criteria.keepLastN());
    policy.setKeepDays(criteria.keepDays());
    policy.setPrereleaseOnly(criteria.prereleaseOnly());

    return toItem(this.policyRepository.save(policy));
  }

  @Transactional
  public RetentionPolicyItem updateStatus(final UUID repoId, final boolean enabled) {

    final var policy = this.requirePolicy(repoId);

    policy.setEnabled(enabled);
    policy.setNextRunAt(enabled ? now() : null);
    policy.setRunRequested(false);

    return toItem(this.policyRepository.save(policy));
  }

  /** Marks the policy due now; the scheduler picks it up on its next pass. */
  @Transactional
  public void requestRun(final UUID repoId) {

    final var policy = this.requirePolicy(repoId);

    if (!policy.isEnabled()) {
      throw new BadRequestException(ProtocolErrorCodes.RETENTION_POLICY_DISABLED);
    }

    policy.setNextRunAt(now());
    policy.setRunRequested(true);
    this.policyRepository.save(policy);
  }

  /** The enabled policies whose run is due, oldest window first. */
  public List<RetentionPolicy> findDuePolicies(final Instant now, final int limit) {

    return this.policyRepository.findDue(now, Limit.of(limit));
  }

  /**
   * Takes the policy for one run: moves its window on by its cadence. False when another pass took
   * it first or it was changed since it was read.
   */
  @Transactional
  public boolean claim(final RetentionPolicy policy, final Instant now) {

    final var expected = policy.getNextRunAt();

    if (expected == null) {
      return false;
    }

    final var next = now.plus(policy.getCadence().getDuration()).truncatedTo(ChronoUnit.MICROS);

    return this.policyRepository.claim(policy.getId(), expected, now, next) == 1;
  }

  /**
   * The current instant at the precision the database stores, so a window read back compares equal
   * to the one written (the claim matches on it).
   */
  public static Instant now() {

    return Instant.now().truncatedTo(ChronoUnit.MICROS);
  }

  /** The rules of the form, after checking its patterns (400 {@code invalidRegex}). */
  public static RetentionCriteria criteriaOf(final RetentionPolicyForm form) {

    checkRegex(form.getPackageRegex());
    checkRegex(form.getKeepVersionRegex());

    return new RetentionCriteria(
        StringUtils.defaultIfBlank(form.getPackageRegex(), ".*"),
        StringUtils.trimToNull(form.getKeepVersionRegex()),
        form.getKeepLastN(),
        form.getKeepDays(),
        Boolean.TRUE.equals(form.getPrereleaseOnly()));
  }

  public static RetentionCriteria criteriaOf(final RetentionPolicy policy) {

    return new RetentionCriteria(
        policy.getPackageRegex(),
        policy.getKeepVersionRegex(),
        policy.getKeepLastN(),
        policy.getKeepDays(),
        policy.isPrereleaseOnly());
  }

  private RetentionPolicy requirePolicy(final UUID repoId) {

    return this.policyRepository.findById(repoId).orElseGet(() -> this.createDefaultPolicy(repoId));
  }

  private RetentionPolicy createDefaultPolicy(final UUID repoId) {

    final var policy = new RetentionPolicy();

    policy.setRepo(this.repoTxService.requireRepo(repoId));
    policy.setEnabled(false);
    policy.setCadence(RetentionCadence.WEEKLY);
    policy.setPackageRegex(".*");
    policy.setKeepLastN(DEFAULT_KEEP_LAST_N);
    policy.setKeepDays(DEFAULT_KEEP_DAYS);

    return this.policyRepository.save(policy);
  }

  private static void checkRegex(final @Nullable String regex) {

    if (!RetentionRuleUtils.isValidRegex(regex)) {
      throw new BadRequestException(ProtocolErrorCodes.INVALID_REGEX);
    }
  }

  private static RetentionPolicyItem toItem(final RetentionPolicy policy) {

    return new RetentionPolicyItem()
        .enabled(policy.isEnabled())
        .cadence(RetentionPolicyItem.CadenceEnum.valueOf(policy.getCadence().name()))
        .packageRegex(policy.getPackageRegex())
        .keepVersionRegex(policy.getKeepVersionRegex())
        .keepLastN(policy.getKeepLastN())
        .keepDays(policy.getKeepDays())
        .prereleaseOnly(policy.isPrereleaseOnly())
        .lastRunAt(policy.getLastRunAt())
        .nextRunAt(policy.getNextRunAt());
  }
}
