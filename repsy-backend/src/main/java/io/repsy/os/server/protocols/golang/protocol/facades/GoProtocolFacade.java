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
package io.repsy.os.server.protocols.golang.protocol.facades;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.os.server.protocols.golang.shared.go_module.services.GoModuleService;
import io.repsy.os.server.protocols.golang.shared.proxy.services.GoProxyService;
import io.repsy.os.server.protocols.golang.shared.storage.services.GoStorageService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.golang.protocol.facades.AbstractGoProtocolFacade;
import io.repsy.protocols.golang.shared.proxy.GoProxyPath;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

@Component
public class GoProtocolFacade extends AbstractGoProtocolFacade<UUID> {

  private final GoModuleService goModuleService;
  private final GoProxyService goProxyService;

  public GoProtocolFacade(
      final GoStorageService golangStorageService,
      final GoModuleService goModuleService,
      final GoProxyService goProxyService,
      @Value("${repsy.golang.max-module-zip-size:500MB}") final DataSize maxModuleZipSize) {

    super(golangStorageService, goModuleService, maxModuleZipSize.toBytes());
    this.goModuleService = goModuleService;
    this.goProxyService = goProxyService;
  }

  @Override
  public Resource download(final ProtocolContext context) throws IOException {

    try {
      return super.download(context);
    } catch (final ItemNotFoundException e) {
      final var path = this.findUpstreamPath(context).orElseThrow(() -> e);

      return this.goProxyService.find(repoOf(context), path).orElseThrow(() -> e);
    }
  }

  @Override
  public long getContentLength(final ProtocolContext context) throws IOException {

    try {
      return super.download(context).contentLength();
    } catch (final ItemNotFoundException e) {
      final var path = this.findUpstreamPath(context).orElseThrow(() -> e);

      return this.goProxyService.findLength(repoOf(context), path).orElseThrow(() -> e);
    }
  }

  /**
   * Empty when no upstream may be asked. A module the repository holds is its own, with every
   * version: an upstream module of the same path is neither mixed with it nor served in its place.
   */
  private Optional<GoProxyPath> findUpstreamPath(final ProtocolContext context) {

    final var repoInfo = repoOf(context);

    return repoInfo.isProxyEnabled()
        ? GoProxyPath.parse(ProtocolContextUtils.getRelativePath(context).getPath())
            .filter(
                path ->
                    this.goModuleService
                        .findLatestPublishedVersion(repoInfo, path.modulePath())
                        .isEmpty())
        : Optional.empty();
  }

  private static RepoInfo repoOf(final ProtocolContext context) {
    return (RepoInfo) ProtocolContextUtils.<UUID>getRepoInfo(context);
  }
}
