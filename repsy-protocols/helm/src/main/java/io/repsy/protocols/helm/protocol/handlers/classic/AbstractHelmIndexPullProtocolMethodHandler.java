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
package io.repsy.protocols.helm.protocol.handlers.classic;

import static org.springframework.http.HttpHeaders.CONTENT_TYPE;

import io.repsy.libs.protocol.router.PathParser;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.protocols.helm.protocol.HelmProtocolProvider;
import io.repsy.protocols.helm.protocol.facades.HelmProtocolFacade;
import io.repsy.protocols.helm.shared.constants.HelmConstants;
import io.repsy.protocols.helm.shared.index.HelmIndexYaml;
import io.repsy.protocols.helm.shared.index.dtos.HelmIndexInfo;
import io.repsy.protocols.shared.handlers.AbstractFacadeProtocolMethodHandler;
import io.repsy.protocols.shared.handlers.HandlerRoute;
import io.repsy.protocols.shared.repo.dtos.Permission;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

/** Handles GET and HEAD /{repo}/index.yaml — generates and returns the Helm chart index. */
public abstract class AbstractHelmIndexPullProtocolMethodHandler<I>
    extends AbstractFacadeProtocolMethodHandler<HelmProtocolFacade<I>> {

  private static final Pattern INDEX_PATTERN = Pattern.compile("^/index\\.yaml$");

  protected AbstractHelmIndexPullProtocolMethodHandler(
      final PathParser basePathParser,
      final HelmProtocolFacade<I> helmFacade,
      final HelmProtocolProvider provider) {
    super(
        HandlerRoute.of(Permission.READ, HttpMethod.GET)
            .writeOperation(false)
            .path(INDEX_PATTERN.asMatchPredicate())
            .head(),
        basePathParser,
        helmFacade,
        provider);
  }

  @Override
  public ResponseEntity<Object> handle(
      final ProtocolContext context,
      final HttpServletRequest request,
      final HttpServletResponse response)
      throws IOException {

    final var own = this.facade.generateIndex(context);
    final var merged = this.facade.findMergedIndex(context, own);
    final var ok = ResponseEntity.ok().header(CONTENT_TYPE, HelmConstants.CONTENT_TYPE_YAML);

    return merged.isPresent() ? ok.body(merged.get()) : ok.body(serializeToYaml(own));
  }

  /** The status and headers of the {@code GET}. */
  @Override
  public ResponseEntity<Object> handleHead(
      final ProtocolContext context,
      final HttpServletRequest request,
      final HttpServletResponse response)
      throws IOException {

    final var merged = this.facade.findMergedIndex(context, this.facade.generateIndex(context));

    if (merged.isPresent()) {
      merged.get().getInputStream().close();
    }

    return ResponseEntity.ok().header(CONTENT_TYPE, HelmConstants.CONTENT_TYPE_YAML).build();
  }

  protected static String serializeToYaml(final HelmIndexInfo index) {
    return HelmIndexYaml.write(index);
  }
}
