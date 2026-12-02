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
package io.repsy.os.server.protocols.npm.ui.sources;

import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.os.server.protocols.npm.shared.npm_package.dtos.NpmRetentionVersionItem;
import io.repsy.os.server.protocols.npm.shared.npm_package.repositories.PackageVersionRepository;
import io.repsy.os.server.protocols.npm.ui.facades.NpmApiFacade;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.server.protocols.shared.retention.sources.RetentionVersionSource;
import io.repsy.os.server.protocols.shared.retention.utils.RetentionRuleUtils;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The npm versions a retention policy may delete (RPS-2800). The package name is the full name,
 * {@code @scope/name} for a scoped package. A version a dist-tag points to, {@code latest}
 * included, is pinned: deleting it would leave the tag pointing nowhere.
 */
@Component
@RequiredArgsConstructor
public class NpmRetentionVersionSource implements RetentionVersionSource {

  private final PackageVersionRepository packageVersionRepository;
  private final NpmApiFacade npmApiFacade;

  @Override
  public RepoType repoType() {

    return RepoType.NPM;
  }

  @Override
  @Transactional(readOnly = true)
  public List<RetentionVersion> findVersions(final RepoInfo repoInfo) {

    return this.packageVersionRepository.findRetentionVersions(repoInfo.getStorageKey()).stream()
        .map(NpmRetentionVersionSource::toRetentionVersion)
        .toList();
  }

  /** The panel's delete-version route: the scoped one for {@code @scope/name}. */
  @Override
  public BaseUsages deleteVersion(final RepoInfo repoInfo, final RetentionVersion version)
      throws IOException {

    final var fullName = version.packageName();

    if (fullName.startsWith("@") && fullName.indexOf('/') > 1) {
      return this.npmApiFacade.deletePackageVersion(
          repoInfo,
          StringUtils.substringBetween(fullName, "@", "/"),
          StringUtils.substringAfter(fullName, "/"),
          version.version());
    }

    return this.npmApiFacade.deletePackageVersion(repoInfo, null, fullName, version.version());
  }

  private static RetentionVersion toRetentionVersion(final NpmRetentionVersionItem item) {

    final var scope = item.getScope();
    final var fullName = scope == null ? item.getName() : "@" + scope + "/" + item.getName();

    return RetentionVersion.of(
        fullName,
        item.getVersion(),
        item.getCreatedAt(),
        RetentionRuleUtils.isSemVerPrerelease(item.getVersion()),
        item.getPinned(),
        null);
  }
}
