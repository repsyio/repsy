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
package io.repsy.os.server.protocols.golang.ui.sources;

import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.os.server.protocols.golang.shared.go_module.repositories.GoModuleVersionRepository;
import io.repsy.os.server.protocols.golang.ui.facades.GoApiFacade;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.server.protocols.shared.retention.sources.RetentionVersionSource;
import io.repsy.os.server.protocols.shared.retention.utils.RetentionRuleUtils;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

/**
 * The Go module versions a retention policy may delete (RPS-2800). The module path is the package.
 * A version is a prerelease by SemVer once its leading {@code v} is dropped, so a pseudo-version
 * ({@code v0.0.0-20240101120000-abcdef123456}) is one too. Go records no size per version.
 */
@Component
@RequiredArgsConstructor
public class GoRetentionVersionSource implements RetentionVersionSource {

  private final GoModuleVersionRepository versionRepository;
  private final GoApiFacade goApiFacade;

  @Override
  public RepoType repoType() {

    return RepoType.GOLANG;
  }

  @Override
  public List<RetentionVersion> findVersions(final RepoInfo repoInfo) {

    return this.versionRepository.findRetentionVersionsByRepoId(repoInfo.getStorageKey()).stream()
        .map(
            v ->
                RetentionVersion.of(
                    v.getPackageName(),
                    v.getVersion(),
                    v.getCreatedAt(),
                    isPrerelease(v.getVersion()),
                    false,
                    null))
        .toList();
  }

  /** The panel's {@code DELETE .../versions?modulePath=&version=}. */
  @Override
  public BaseUsages deleteVersion(final RepoInfo repoInfo, final RetentionVersion version) {

    return this.goApiFacade.deleteModuleVersion(repoInfo, version.packageName(), version.version());
  }

  static boolean isPrerelease(final String version) {

    return RetentionRuleUtils.isSemVerPrerelease(StringUtils.removeStart(version, "v"));
  }
}
