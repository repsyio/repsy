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

import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What an audit event acted on.
 *
 * @param type one of {@link AuditTargetTypes}
 * @param name a readable name of the target (a username, a token name, a repo name)
 * @param repoId the repo the target belongs to, null for one outside a repo
 * @param repoName the name of that repo when the event was recorded
 */
public record AuditTarget(
    String type, String name, @Nullable UUID repoId, @Nullable String repoName) {

  /** A target outside any repo. */
  public static AuditTarget of(final String type, final String name) {
    return new AuditTarget(type, name, null, null);
  }

  /** A target in a repo. */
  public static AuditTarget inRepo(
      final String type, final String name, final UUID repoId, final String repoName) {
    return new AuditTarget(type, name, repoId, repoName);
  }

  /** The repo itself. */
  public static AuditTarget repo(final UUID repoId, final String repoName) {
    return new AuditTarget(AuditTargetTypes.REPO, repoName, repoId, repoName);
  }
}
