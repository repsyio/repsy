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
package io.repsy.os.server.protocols.cargo.protocol.facades;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.os.server.protocols.cargo.shared.proxy.services.CargoProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.cargo.protocol.facades.AbstractCargoProtocolFacade;
import io.repsy.protocols.cargo.protocol.utils.CrateUtils;
import io.repsy.protocols.cargo.shared.crate.services.CargoCrateService;
import io.repsy.protocols.cargo.shared.storage.services.CargoStorageService;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import lombok.SneakyThrows;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.ObjectMapper;

@Component
public class CargoProtocolFacade extends AbstractCargoProtocolFacade<UUID, UUID> {

  private final CargoCrateService<UUID, UUID> cargoCrateService;
  private final CargoProxyService cargoProxyService;

  public CargoProtocolFacade(
      final CargoStorageService cargoStorageService,
      final CargoCrateService<UUID, UUID> cargoCrateService,
      final ObjectMapper objectMapper,
      @Value("${repsy.cargo.max-crate-size:100MB}") final DataSize maxCrateSize,
      final CargoProxyService cargoProxyService) {

    super(cargoStorageService, cargoCrateService, objectMapper, maxCrateSize.toBytes());
    this.cargoCrateService = cargoCrateService;
    this.cargoProxyService = cargoProxyService;
  }

  @Override
  public Optional<Resource> findUpstreamIndex(final ProtocolContext context) throws IOException {

    final var crateName = CrateUtils.extractLastSegment(context);

    return this.mayAskUpstream(context, crateName)
        ? this.cargoProxyService
            .findIndex(repoOf(context), crateName)
            .map(index -> new ByteArrayResource(index.content().getBytes(StandardCharsets.UTF_8)))
        : Optional.empty();
  }

  @Override
  @SneakyThrows
  public Resource download(final ProtocolContext context) {

    try {
      return super.download(context);
    } catch (final ItemNotFoundException e) {
      final var crateName = CrateUtils.extractRequestedCrateName(context);

      if (!this.mayAskUpstream(context, crateName)) {
        throw e;
      }

      return this.cargoProxyService
          .findCrate(repoOf(context), crateName, versionOf(context))
          .orElseThrow(() -> e);
    }
  }

  @Override
  public long getCrateLength(final ProtocolContext context) throws IOException {

    try {
      return super.getCrateLength(context);
    } catch (final ItemNotFoundException e) {
      final var crateName = CrateUtils.extractRequestedCrateName(context);

      if (!this.mayAskUpstream(context, crateName)) {
        throw e;
      }

      return this.cargoProxyService
          .findCrateLength(repoOf(context), crateName, versionOf(context))
          .orElseThrow(() -> e);
    }
  }

  /**
   * A crate the repository holds is its own, with every version: an upstream crate of an equivalent
   * name (case, {@code -} and {@code _}) is neither mixed with it nor served in its place.
   */
  private boolean mayAskUpstream(final ProtocolContext context, final String crateName) {

    final var repoInfo = repoOf(context);

    return repoInfo.isProxyEnabled()
        && this.cargoCrateService.getIndexEntries(repoInfo, crateName).isEmpty();
  }

  private static String versionOf(final ProtocolContext context) {
    return CrateUtils.extractCrateNameAndVersion(context).getSecond();
  }

  private static RepoInfo repoOf(final ProtocolContext context) {
    return (RepoInfo) ProtocolContextUtils.<UUID>getRepoInfo(context);
  }
}
