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
package io.repsy.protocols.docker.shared.utils;

import io.repsy.core.error_handling.exceptions.AccessNotAllowedException;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import io.repsy.protocols.shared.repo.dtos.BaseRepoInfo;
import lombok.experimental.UtilityClass;

/**
 * Checks the reference a manifest pull or HEAD names against the repo's pull policy (RPS-2784).
 * Both products call it before anything is read: Repsy OS from {@code DockerManifestReader}, Repsy
 * Cloud also from a pre-processor ahead of its manifest cache and proxy, so neither a cached tag
 * nor an upstream lookup gets around it.
 */
@UtilityClass
public final class DockerPullPolicyUtils {

  /**
   * Refuses a pull by tag when the repo serves manifests by digest only. A reference with a {@code
   * :} is a digest (a tag can never contain one), whatever its algorithm: an unsupported or
   * malformed digest is left to the normal lookup, which answers it as before.
   *
   * @param repoInfo The repo the manifest is pulled from
   * @param reference The tag or digest from the pull path
   * @throws AccessNotAllowedException {@code dockerPullByTagDisabled} for a tag in a digest-only
   *     repo
   */
  public static void rejectPullByTag(final BaseRepoInfo<?> repoInfo, final String reference) {

    if (repoInfo.isDigestOnlyPull() && reference.indexOf(':') < 0) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.DOCKER_PULL_BY_TAG_DISABLED);
    }
  }
}
