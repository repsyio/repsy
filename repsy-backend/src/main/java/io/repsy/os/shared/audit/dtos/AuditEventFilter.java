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
package io.repsy.os.shared.audit.dtos;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The filters of an audit log list or export (RPS-2848). Every filter is optional; an empty one
 * matches every event.
 *
 * @param query a case-insensitive contains match on the actor name or the target name
 * @param actions the exact action codes, any of them; empty for every action
 * @param actorName the actor's name, exact but case-insensitive
 * @param repoId the repository's id, for the per-repository routes
 * @param repoName the repository's name as it was recorded, exact
 * @param from the first instant, inclusive
 * @param to the last instant, exclusive
 */
public record AuditEventFilter(
    @Nullable String query,
    List<String> actions,
    @Nullable String actorName,
    @Nullable AuditActorType actorType,
    @Nullable AuditOutcome outcome,
    @Nullable UUID repoId,
    @Nullable String repoName,
    @Nullable Instant from,
    @Nullable Instant to) {

  public AuditEventFilter {
    actions = List.copyOf(actions);
  }

  /** The same filter, ending at {@code cutoff} when it ends later or not at all. */
  public AuditEventFilter endingBy(final Instant cutoff) {
    final var end = this.to == null || this.to.isAfter(cutoff) ? cutoff : this.to;

    return new AuditEventFilter(
        this.query,
        this.actions,
        this.actorName,
        this.actorType,
        this.outcome,
        this.repoId,
        this.repoName,
        this.from,
        end);
  }
}
