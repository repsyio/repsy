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
package io.repsy.os.server.protocols.nuget.ui.sources;

import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.os.server.protocols.nuget.shared.packages.repositories.NuGetPackageVersionRepository;
import io.repsy.os.server.protocols.nuget.ui.facades.NuGetApiFacade;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.server.protocols.shared.retention.sources.RetentionVersionSource;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * The NuGet package versions a retention policy may delete (RPS-2800). A version is a prerelease
 * when the package says so ({@code is_prerelease}); NuGet records no size per version.
 */
@Component
@RequiredArgsConstructor
public class NuGetRetentionVersionSource implements RetentionVersionSource {

  private final NuGetPackageVersionRepository versionRepository;
  private final NuGetApiFacade nugetApiFacade;

  @Override
  public RepoType repoType() {

    return RepoType.NUGET;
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
                    v.isPrerelease(),
                    false,
                    null))
        .toList();
  }

  /** The panel's {@code DELETE .../versions/{version}}: the row, the files and the event. */
  @Override
  public BaseUsages deleteVersion(final RepoInfo repoInfo, final RetentionVersion version) {

    return this.nugetApiFacade
        .deleteVersion(repoInfo, version.packageName(), version.version())
        .usages();
  }
}
