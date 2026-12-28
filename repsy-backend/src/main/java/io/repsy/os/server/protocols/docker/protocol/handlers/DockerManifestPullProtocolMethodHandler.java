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
package io.repsy.os.server.protocols.docker.protocol.handlers;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.protocol.router.PathParser;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.os.server.protocols.docker.shared.proxy.services.DockerProxyService;
import io.repsy.protocols.docker.protocol.DockerProtocolProvider;
import io.repsy.protocols.docker.protocol.facades.DockerProtocolFacade;
import io.repsy.protocols.docker.protocol.handlers.AbstractDockerManifestPullProtocolMethodHandler;
import io.repsy.protocols.oci.dtos.OciManifestInfo;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

@Component
public class DockerManifestPullProtocolMethodHandler
    extends AbstractDockerManifestPullProtocolMethodHandler<UUID> {

  private final DockerProxyService dockerProxyService;

  public DockerManifestPullProtocolMethodHandler(
      @Qualifier("osDockerPathParser") final PathParser basePathParser,
      final DockerProtocolFacade<UUID> dockerFacade,
      final DockerProtocolProvider provider,
      final DockerProxyService dockerProxyService) {
    super(basePathParser, dockerFacade, provider);
    this.dockerProxyService = dockerProxyService;
  }

  /** What the repository holds wins; a proxy repository then asks its cache and its upstreams. */
  @Override
  protected OciManifestInfo getManifest(
      final ProtocolContext context,
      final HttpServletRequest request,
      final String name,
      final String reference)
      throws Exception {

    try {
      return super.getManifest(context, request, name, reference);
    } catch (final ItemNotFoundException e) {
      return this.dockerProxyService.findManifest(context, name, reference).orElseThrow(() -> e);
    }
  }
}
