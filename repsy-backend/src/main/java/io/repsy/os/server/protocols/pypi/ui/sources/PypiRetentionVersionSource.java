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
package io.repsy.os.server.protocols.pypi.ui.sources;

import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.os.server.protocols.pypi.shared.python_package.dtos.PypiRetentionVersionItem;
import io.repsy.os.server.protocols.pypi.shared.python_package.repositories.ReleaseRepository;
import io.repsy.os.server.protocols.pypi.ui.facades.PypiApiFacade;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.server.protocols.shared.retention.sources.RetentionVersionSource;
import io.repsy.os.server.protocols.shared.retention.utils.RetentionRuleUtils;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The PyPI releases a retention policy may delete (RPS-2800). The package name is the normalized
 * one (PEP 503), as the panel shows it; a PEP 440 pre or development release is a prerelease.
 */
@Component
@RequiredArgsConstructor
public class PypiRetentionVersionSource implements RetentionVersionSource {

  private final ReleaseRepository releaseRepository;
  private final PypiApiFacade pypiApiFacade;

  @Override
  public RepoType repoType() {

    return RepoType.PYPI;
  }

  @Override
  @Transactional(readOnly = true)
  public List<RetentionVersion> findVersions(final RepoInfo repoInfo) {

    return this.releaseRepository.findRetentionVersions(repoInfo.getStorageKey()).stream()
        .map(PypiRetentionVersionSource::toRetentionVersion)
        .toList();
  }

  /** The panel's delete-version route. */
  @Override
  public BaseUsages deleteVersion(final RepoInfo repoInfo, final RetentionVersion version) {

    return this.pypiApiFacade.deleteRelease(repoInfo, version.packageName(), version.version());
  }

  private static RetentionVersion toRetentionVersion(final PypiRetentionVersionItem item) {

    return RetentionVersion.of(
        item.getPackageName(),
        item.getVersion(),
        item.getCreatedAt(),
        RetentionRuleUtils.isPep440Prerelease(item.getVersion()),
        false,
        null);
  }
}
