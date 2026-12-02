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
package io.repsy.os.server.protocols.helm.ui.sources;

import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.os.server.protocols.helm.shared.chart.repositories.HelmChartVersionRepository;
import io.repsy.os.server.protocols.helm.ui.facades.HelmApiFacade;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.server.protocols.shared.retention.sources.RetentionVersionSource;
import io.repsy.os.server.protocols.shared.retention.utils.RetentionRuleUtils;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * The Helm chart versions a retention policy may delete (RPS-2800), pushed the classic way or as
 * OCI: both are a {@code helm_chart_version} row. A version is a prerelease by SemVer. The delete
 * takes the OCI manifests of the version with it, and {@code index.yaml} is built from the rows, so
 * it no longer lists the version.
 */
@Component
@RequiredArgsConstructor
public class HelmRetentionVersionSource implements RetentionVersionSource {

  private final HelmChartVersionRepository versionRepository;
  private final HelmApiFacade helmApiFacade;

  @Override
  public RepoType repoType() {

    return RepoType.HELM;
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
                    RetentionRuleUtils.isSemVerPrerelease(v.getVersion()),
                    false,
                    v.getSize()))
        .toList();
  }

  /** The panel's {@code DELETE .../versions/{version}}. */
  @Override
  public BaseUsages deleteVersion(final RepoInfo repoInfo, final RetentionVersion version)
      throws IOException {

    return this.helmApiFacade.delete(repoInfo, version.packageName(), version.version());
  }
}
