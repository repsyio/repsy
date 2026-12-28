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
package io.repsy.os.server.protocols.maven.protocol.handlers;

import io.repsy.libs.protocol.router.PathParser;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.protocols.maven.protocol.MavenProtocolProvider;
import io.repsy.protocols.maven.protocol.facades.contracts.MavenProtocolFacade;
import io.repsy.protocols.maven.protocol.handlers.AbstractMavenDownloadProtocolMethodHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

@Component
public class MavenDownloadProtocolMethodHandler extends AbstractMavenDownloadProtocolMethodHandler {

  public MavenDownloadProtocolMethodHandler(
      @Qualifier("osMavenPathParser") final PathParser pathParser,
      final MavenProtocolFacade mavenFacade,
      final MavenProtocolProvider protocolProvider) {

    super(pathParser, mavenFacade, protocolProvider);
  }

  @Override
  public ResponseEntity<Object> handle(
      final ProtocolContext context,
      final HttpServletRequest request,
      final HttpServletResponse response)
      throws Exception {

    try {
      return super.handle(context, request, response);
    } catch (final UpstreamUnavailableException _) {
      return badGateway();
    }
  }

  @Override
  public ResponseEntity<Object> handleHead(
      final ProtocolContext context,
      final HttpServletRequest request,
      final HttpServletResponse response)
      throws Exception {

    try {
      return super.handleHead(context, request, response);
    } catch (final UpstreamUnavailableException _) {
      return badGateway();
    }
  }

  /** Not a 404: Maven remembers one, and would not ask again once the upstream is back. */
  private static ResponseEntity<Object> badGateway() {
    return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
  }
}
