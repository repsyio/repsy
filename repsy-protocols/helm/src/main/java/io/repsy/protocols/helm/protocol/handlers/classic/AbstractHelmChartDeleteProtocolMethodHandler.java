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

import io.repsy.libs.protocol.router.PathParser;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.protocols.helm.protocol.HelmProtocolProvider;
import io.repsy.protocols.helm.protocol.facades.HelmProtocolFacade;
import io.repsy.protocols.shared.constants.ProtocolAuditActions;
import io.repsy.protocols.shared.dtos.ProtocolAuditEvent;
import io.repsy.protocols.shared.handlers.AbstractFacadeProtocolMethodHandler;
import io.repsy.protocols.shared.handlers.HandlerRoute;
import io.repsy.protocols.shared.repo.dtos.Permission;
import io.repsy.protocols.shared.utils.ProtocolAuditUtils;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.regex.Pattern;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Handles DELETE /{repo}/api/charts/{name}/{version} — removes a chart from the registry. It
 * removes stored files, so it needs {@link Permission#MANAGE} like the panel's delete, and a deploy
 * token never has it (RPS-1424).
 */
public abstract class AbstractHelmChartDeleteProtocolMethodHandler<I>
    extends AbstractFacadeProtocolMethodHandler<HelmProtocolFacade<I>> {

  private static final Pattern CHART_DELETE_PATTERN =
      Pattern.compile("^/api/charts/([^/]+)/([^/]+)$");

  protected AbstractHelmChartDeleteProtocolMethodHandler(
      final PathParser basePathParser,
      final HelmProtocolFacade<I> helmFacade,
      final HelmProtocolProvider provider) {
    super(
        HandlerRoute.of(Permission.MANAGE, HttpMethod.DELETE)
            .writeOperation(true)
            .path(CHART_DELETE_PATTERN.asMatchPredicate()),
        basePathParser,
        helmFacade,
        provider);
  }

  @Override
  public ResponseEntity<Object> handle(
      final ProtocolContext context,
      final HttpServletRequest request,
      final HttpServletResponse response)
      throws Exception {

    final var relativePath = ProtocolContextUtils.getRelativePath(context).getPath();
    final var matcher = CHART_DELETE_PATTERN.matcher(relativePath);

    if (!matcher.matches()) {
      return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
    }

    final var name = matcher.group(1);
    final var version = matcher.group(2);

    this.facade.deleteChart(context, name, version);

    ProtocolAuditUtils.add(
        context,
        ProtocolAuditEvent.onVersion(ProtocolAuditActions.PACKAGE_VERSION_DELETE, name, version));

    return ResponseEntity.ok().build();
  }
}
