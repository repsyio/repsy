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
package io.repsy.os.shared.audit.services;

import io.repsy.os.shared.audit.configs.AuditProperties;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.dtos.AuditOutcome;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.entities.AuditEvent;
import io.repsy.os.shared.audit.utils.AuditCallerUtils;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Records the audit log (RPS-2846, epic RPS-2845).
 *
 * <ul>
 *   <li>{@link #record} writes the event of a change that succeeded, in the change's transaction
 *       (see {@link AuditEventTxService#save}). A failure to write it fails the change: a change
 *       without its event is what the log must not have.
 *   <li>{@link #recordFailure} writes a refused or failed attempt (a wrong password, a refused
 *       token) in a transaction of its own and never fails the request. One source IP adds at most
 *       {@code repsy.audit.max-failures-per-minute} of them a minute; the rest are only logged.
 * </ul>
 *
 * <p>{@code details} takes only the keys of {@link AuditDetailKeys}, so no secret reaches the log;
 * a string value is cut to 255 characters, and a document over 4 KB is replaced by {@code
 * {"truncated": true}}.
 */
@Slf4j
@Service
public class AuditEventService {

  static final int MAX_DETAILS_LENGTH = 4096;
  static final int MAX_DETAIL_VALUE_LENGTH = 255;
  static final int MAX_TARGET_NAME = 512;
  static final int MAX_NAME = 255;
  static final int MAX_TRACKED_SOURCES = 10_000;
  static final String TRUNCATED_DETAILS = "{\"truncated\":true}";

  private final AuditEventTxService auditEventTxService;
  private final ObjectMapper objectMapper;
  private final AuditProperties properties;

  private Clock clock = Clock.systemUTC();

  private final Map<String, AtomicInteger> failuresThisMinute = new ConcurrentHashMap<>();
  private volatile long failureMinute = -1;

  public AuditEventService(
      final AuditEventTxService auditEventTxService,
      final ObjectMapper objectMapper,
      final AuditProperties properties) {

    this.auditEventTxService = auditEventTxService;
    this.objectMapper = objectMapper;
    this.properties = properties;
  }

  /** For tests that move time. */
  @Autowired(required = false)
  void setClock(final @Nullable Clock clock) {
    if (clock != null) {
      this.clock = clock;
    }
  }

  /** Records a change the caller of the current request made. */
  public void record(final String action, final AuditTarget target) {
    this.record(action, target, Map.of());
  }

  /** Records a change the caller of the current request made, with details. */
  public void record(final String action, final AuditTarget target, final Map<String, ?> details) {

    this.auditEventTxService.save(
        this.build(AuditCallerUtils.current(), action, target, AuditOutcome.SUCCESS, details));
  }

  /**
   * Records a change made by {@code actor}, for a request that proves who its caller is in the same
   * call that makes the change (a login).
   */
  public void recordAs(
      final AuditActor actor,
      final String action,
      final AuditTarget target,
      final Map<String, ?> details) {

    AuditCallerUtils.remember(actor);
    this.auditEventTxService.save(this.build(actor, action, target, AuditOutcome.SUCCESS, details));
  }

  /**
   * Records an attempt that was refused or failed. Best effort: it never throws, and it is capped
   * per source IP and minute.
   */
  public void recordFailure(
      final AuditActor actor,
      final String action,
      final AuditTarget target,
      final AuditOutcome outcome,
      final Map<String, ?> details) {

    final var sourceIp = AuditCallerUtils.sourceIp();

    if (!this.tryCountFailure(Objects.requireNonNullElse(sourceIp, ""))) {
      log.info(
          "Audit failure not stored (rate cap): action={}, actor={}, sourceIp={}",
          action,
          actor.name(),
          sourceIp);
      return;
    }

    try {
      this.auditEventTxService.saveInNewTransaction(
          this.build(actor, action, target, outcome, details));
    } catch (final RuntimeException e) {
      log.warn("Could not store an audit failure event: action={}", action, e);
    }
  }

  /**
   * Records a failure that was counted over a window and is written once, after the request that
   * saw it ended (RPS-2847): the client's address and agent are given, not read from a request.
   * Best effort, like {@link #recordFailure}, but not capped: the caller already aggregated.
   */
  public void recordAggregatedFailure(
      final AuditActor actor,
      final String action,
      final AuditTarget target,
      final @Nullable String sourceIp,
      final @Nullable String userAgent,
      final Map<String, ?> details) {

    try {
      final var event = this.build(actor, action, target, AuditOutcome.FAILED, details);
      event.setSourceIp(sourceIp);
      event.setUserAgent(userAgent);
      this.auditEventTxService.saveInNewTransaction(event);
    } catch (final RuntimeException e) {
      log.warn("Could not store an aggregated audit failure: action={}", action, e);
    }
  }

  private AuditEvent build(
      final AuditActor actor,
      final String action,
      final AuditTarget target,
      final AuditOutcome outcome,
      final Map<String, ?> details) {

    final var event = new AuditEvent();
    event.setCreatedAt(Instant.now(this.clock).truncatedTo(ChronoUnit.MICROS));
    event.setActorType(actor.type());
    event.setActorId(actor.id());
    event.setActorName(Objects.requireNonNull(AuditCallerUtils.truncate(actor.name(), MAX_NAME)));
    event.setCredentialName(AuditCallerUtils.truncate(actor.credentialName(), MAX_NAME));
    event.setChannel(actor.channel());
    event.setSourceIp(AuditCallerUtils.sourceIp());
    event.setUserAgent(AuditCallerUtils.userAgent());
    event.setAction(action);
    event.setTargetType(target.type());
    event.setTargetName(
        Objects.requireNonNull(AuditCallerUtils.truncate(target.name(), MAX_TARGET_NAME)));
    event.setRepoId(target.repoId());
    event.setRepoName(AuditCallerUtils.truncate(target.repoName(), MAX_NAME));
    event.setOutcome(outcome);
    event.setDetails(this.toJson(details));
    return event;
  }

  @Nullable String toJson(final Map<String, ?> details) {

    if (details.isEmpty()) {
      return null;
    }

    final var bounded = new LinkedHashMap<String, @Nullable Object>();

    details.forEach(
        (key, value) -> {
          if (!AuditDetailKeys.ALL.contains(key)) {
            throw new IllegalArgumentException("Not an audit detail key: " + key);
          }
          bounded.put(key, bound(value));
        });

    try {
      final var json = this.objectMapper.writeValueAsString(bounded);
      return json.length() <= MAX_DETAILS_LENGTH ? json : TRUNCATED_DETAILS;
    } catch (final JacksonException e) {
      log.warn("Could not write audit details", e);
      return TRUNCATED_DETAILS;
    }
  }

  private static @Nullable Object bound(final @Nullable Object value) {

    return switch (value) {
      case null -> null;
      case String text -> AuditCallerUtils.truncate(text, MAX_DETAIL_VALUE_LENGTH);
      case Map<?, ?> map -> {
        final var copy = new LinkedHashMap<String, @Nullable Object>();
        map.forEach((key, nested) -> copy.put(String.valueOf(key), bound(nested)));
        yield copy;
      }
      case Collection<?> items -> items.stream().map(AuditEventService::bound).toList();
      case Boolean _, Number _ -> value;
      default -> AuditCallerUtils.truncate(value.toString(), MAX_DETAIL_VALUE_LENGTH);
    };
  }

  private boolean tryCountFailure(final String sourceIp) {

    final var minute = Instant.now(this.clock).getEpochSecond() / 60;

    if (minute != this.failureMinute) {
      synchronized (this.failuresThisMinute) {
        if (minute != this.failureMinute) {
          this.failuresThisMinute.clear();
          this.failureMinute = minute;
        }
      }
    }

    if (this.failuresThisMinute.size() >= MAX_TRACKED_SOURCES
        && !this.failuresThisMinute.containsKey(sourceIp)) {
      return false;
    }

    return this.failuresThisMinute
            .computeIfAbsent(sourceIp, _ -> new AtomicInteger())
            .incrementAndGet()
        <= this.properties.maxFailuresPerMinute();
  }
}
