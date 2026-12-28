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
package io.repsy.os.server.protocols.maven.protocol.facades;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.os.server.protocols.maven.shared.proxy.services.MavenProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.maven.protocol.facades.AbstractMavenProtocolFacade;
import io.repsy.protocols.maven.shared.artifact.services.contracts.ArtifactService;
import io.repsy.protocols.maven.shared.storage.services.MavenStorageService;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import java.util.UUID;
import lombok.SneakyThrows;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

@Component
public class MavenProtocolFacade extends AbstractMavenProtocolFacade<UUID> {

  private final MavenProxyService mavenProxyService;

  public MavenProtocolFacade(
      final MavenStorageService<UUID> mavenStorageService,
      final ArtifactService<UUID> artifactService,
      final MavenProxyService mavenProxyService) {

    super(mavenStorageService, artifactService);
    this.mavenProxyService = mavenProxyService;
  }

  /** What the repository holds wins; a proxy repository then asks its cache and its upstreams. */
  @Override
  @SneakyThrows
  public Resource download(final ProtocolContext context) {

    try {
      return super.download(context);
    } catch (final ItemNotFoundException e) {
      final var repoInfo = (RepoInfo) ProtocolContextUtils.<UUID>getRepoInfo(context);

      if (!repoInfo.isProxyEnabled()) {
        throw e;
      }

      final var path = ProtocolContextUtils.getRelativePath(context).getPath();

      return this.mavenProxyService.find(repoInfo, path).orElseThrow(() -> e);
    }
  }
}
