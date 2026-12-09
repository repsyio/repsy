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

import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.dtos.AuditChannel;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.utils.AuditCallerUtils;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Records the refused credentials of the protocol routes (RPS-2847), aggregated: one event per
 * client address and repo for every {@link #WINDOW} in which that client was refused, with the
 * number of refusals in {@code details.count} (decision 2 of RPS-2845). A package client that
 * retries a wrong password, or a scanner of the internet, would otherwise write a row a request.
 *
 * <p>The counts are held in memory and written by {@code ProtocolAuthFailureFlushTask} once their
 * window has passed, and all of them on shutdown; a crash loses at most one window. The probe ban
 * and {@code AuthFailureThrottle} are not touched: this only reports. At most {@link
 * #MAX_TRACKED_WINDOWS} windows are held; refusals beyond that are only logged.
 */
@Slf4j
@Service
public class ProtocolAuthFailureAuditService {

  static final Duration WINDOW = Duration.ofMinutes(10);
  static final int MAX_TRACKED_WINDOWS = 10_000;

  private final AuditEventService auditEventService;
  private final Map<Key, Window> windows = new ConcurrentHashMap<>();

  private Clock clock = Clock.systemUTC();

  public ProtocolAuthFailureAuditService(final AuditEventService auditEventService) {
    this.auditEventService = auditEventService;
  }

  /** For tests that move time. */
  @Autowired(required = false)
  void setClock(final @Nullable Clock clock) {
    if (clock != null) {
      this.clock = clock;
    }
  }

  /** Counts one refused credential of the current request on the repo's protocol routes. */
  public void count(final UUID repoId, final String repoName) {

    final var sourceIp = Objects.requireNonNullElse(AuditCallerUtils.sourceIp(), "");
    final var key = new Key(sourceIp, repoId);
    final var now = Instant.now(this.clock);

    if (this.windows.size() >= MAX_TRACKED_WINDOWS && !this.windows.containsKey(key)) {
      log.info(
          "Protocol auth failure not aggregated (too many windows): repo={}, sourceIp={}",
          repoName,
          sourceIp);
      return;
    }

    this.windows
        .computeIfAbsent(key, _ -> new Window(repoName, now, AuditCallerUtils.userAgent()))
        .count(now);
  }

  /** Writes the windows that have passed; the flush task calls it every minute. */
  public int flushExpired() {
    return this.flush(Instant.now(this.clock).minus(WINDOW));
  }

  /** Writes every window, passed or not, when the instance stops. */
  @PreDestroy
  public int flushAll() {
    return this.flush(Instant.MAX);
  }

  private int flush(final Instant startedBefore) {

    var written = 0;

    for (final var entry : new ArrayList<>(this.windows.entrySet())) {
      final var window = entry.getValue();

      if (window.startedAt().isBefore(startedBefore)
          && this.windows.remove(entry.getKey(), window)) {
        this.write(entry.getKey(), window);
        written++;
      }
    }

    return written;
  }

  private void write(final Key key, final Window window) {

    this.auditEventService.recordAggregatedFailure(
        AuditActor.anonymous().withChannel(AuditChannel.PROTOCOL),
        AuditActions.AUTH_PROTOCOL_LOGIN,
        AuditTarget.repo(key.repoId(), window.repoName()),
        key.sourceIp().isEmpty() ? null : key.sourceIp(),
        window.userAgent(),
        Map.of(
            AuditDetailKeys.COUNT,
            window.total(),
            AuditDetailKeys.FIRST_AT,
            window.startedAt().toString(),
            AuditDetailKeys.LAST_AT,
            window.lastAt().toString()));
  }

  /** How many windows are held now, for tests. */
  int trackedWindows() {
    return this.windows.size();
  }

  private record Key(String sourceIp, UUID repoId) {}

  /** The refusals of one client on one repo since {@code startedAt}. */
  private static final class Window {

    private final String repoName;
    private final Instant startedAt;
    private final @Nullable String userAgent;
    private int total;
    private Instant lastAt;

    Window(final String repoName, final Instant startedAt, final @Nullable String userAgent) {
      this.repoName = repoName;
      this.startedAt = startedAt;
      this.userAgent = userAgent;
      this.lastAt = startedAt;
    }

    synchronized void count(final Instant at) {
      this.total++;
      this.lastAt = at;
    }

    String repoName() {
      return this.repoName;
    }

    Instant startedAt() {
      return this.startedAt;
    }

    @Nullable String userAgent() {
      return this.userAgent;
    }

    synchronized int total() {
      return this.total;
    }

    synchronized Instant lastAt() {
      return this.lastAt;
    }
  }
}
