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
package io.repsy.os.server.protocols.shared.retention.sources;

import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.IOException;
import java.util.List;

/**
 * What a package format tells the retention policy (RPS-2799): which versions a repo holds and how
 * to delete one. The rules, the run history, the usage update and the error handling stay in {@code
 * RetentionPolicyFacade}, which knows no format.
 */
public interface RetentionVersionSource {

  /** The type of the repos this source serves. */
  RepoType repoType();

  /**
   * Every version of every package of the repo, in any order. A version the format must never lose
   * to a policy (an npm version a dist-tag points to) is {@link RetentionVersion#pinned()}.
   */
  List<RetentionVersion> findVersions(RepoInfo repoInfo);

  /**
   * Deletes the version through the same path as the panel's delete-version route: storage,
   * metadata, indexes and the deletion events stay right. The usage is not updated here; the caller
   * applies what this returns.
   *
   * @return the usage change, a negative disk usage for the bytes freed
   */
  BaseUsages deleteVersion(RepoInfo repoInfo, RetentionVersion version) throws IOException;
}
