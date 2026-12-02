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
package io.repsy.protocols.docker.protocol.handlers;

import io.repsy.libs.protocol.router.PathParser;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.protocols.docker.protocol.DockerProtocolProvider;
import io.repsy.protocols.docker.protocol.facades.DockerProtocolFacade;
import io.repsy.protocols.docker.shared.utils.DockerPullPolicyUtils;
import io.repsy.protocols.oci.dtos.OciManifestInfo;
import io.repsy.protocols.oci.handlers.AbstractOciManifestCheckProtocolMethodHandler;
import io.repsy.protocols.shared.handlers.HandlerRoute;
import io.repsy.protocols.shared.repo.dtos.Permission;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import org.springframework.http.HttpMethod;

/**
 * The Docker manifest check: a missing image or manifest is the facade's exception, so the 404
 * carries the OCI error body.
 */
public abstract class AbstractDockerManifestCheckProtocolMethodHandler<I>
    extends AbstractOciManifestCheckProtocolMethodHandler<DockerProtocolFacade<I>> {

  protected AbstractDockerManifestCheckProtocolMethodHandler(
      final PathParser basePathParser,
      final DockerProtocolFacade<I> dockerFacade,
      final DockerProtocolProvider provider) {
    super(
        HandlerRoute.of(Permission.READ, HttpMethod.HEAD), basePathParser, dockerFacade, provider);
  }

  @Override
  protected Optional<OciManifestInfo> findManifest(
      final ProtocolContext context,
      final HttpServletRequest request,
      final String name,
      final String reference)
      throws Exception {

    final var repoInfo = ProtocolContextUtils.getRepoInfo(context);

    // RPS-2797: containerd checks the tag before every push, so a digest-only repo answers a
    // pusher's HEAD by tag. Asked only when the tag would be refused, so no other HEAD pays for it.
    if (DockerPullPolicyUtils.refusesTag(repoInfo, reference)
        && this.mayPush(context, request, name)) {
      context.addProperty(DockerPullPolicyUtils.TAG_HEAD_BY_PUSHER, true);
    }

    return Optional.of(
        DockerManifests.toOci(
            this.facade.getManifest(context, reference, name, request.getServletPath())));
  }

  /**
   * Whether the caller may push to the image the HEAD names, so that a digest-only repo answers its
   * HEAD by tag (RPS-2797). Each product checks it against its own credentials; nobody may by
   * default.
   *
   * @param context The request's context
   * @param request The HEAD request
   * @param name The image name from the path
   * @return {@code true} when the caller's credential may push to the image
   */
  protected boolean mayPush(
      final ProtocolContext context, final HttpServletRequest request, final String name) {
    return false;
  }
}
