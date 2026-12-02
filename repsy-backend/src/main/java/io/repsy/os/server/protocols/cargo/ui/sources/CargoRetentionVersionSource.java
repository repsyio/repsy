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
package io.repsy.os.server.protocols.cargo.ui.sources;

import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.os.server.protocols.cargo.shared.crate.dtos.CargoRetentionVersionItem;
import io.repsy.os.server.protocols.cargo.shared.crate.repositories.CargoCrateIndexRepository;
import io.repsy.os.server.protocols.cargo.ui.facades.CargoApiFacade;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.server.protocols.shared.retention.sources.RetentionVersionSource;
import io.repsy.os.server.protocols.shared.retention.utils.RetentionRuleUtils;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The crate versions a retention policy may delete (RPS-2800), yanked ones included. Deleting one
 * removes it from the sparse index and storage, as the panel does; it is not a yank.
 */
@Component
@RequiredArgsConstructor
public class CargoRetentionVersionSource implements RetentionVersionSource {

  private final CargoCrateIndexRepository crateIndexRepository;
  private final CargoApiFacade cargoApiFacade;

  @Override
  public RepoType repoType() {

    return RepoType.CARGO;
  }

  @Override
  @Transactional(readOnly = true)
  public List<RetentionVersion> findVersions(final RepoInfo repoInfo) {

    return this.crateIndexRepository.findRetentionVersions(repoInfo.getStorageKey()).stream()
        .map(CargoRetentionVersionSource::toRetentionVersion)
        .toList();
  }

  /** The panel's delete-version route. */
  @Override
  public BaseUsages deleteVersion(final RepoInfo repoInfo, final RetentionVersion version)
      throws IOException {

    return this.cargoApiFacade.deleteCrateVersion(
        repoInfo, version.packageName(), version.version());
  }

  private static RetentionVersion toRetentionVersion(final CargoRetentionVersionItem item) {

    return RetentionVersion.of(
        item.getCrateName(),
        item.getVersion(),
        item.getCreatedAt(),
        RetentionRuleUtils.isSemVerPrerelease(item.getVersion()),
        false,
        null);
  }
}
