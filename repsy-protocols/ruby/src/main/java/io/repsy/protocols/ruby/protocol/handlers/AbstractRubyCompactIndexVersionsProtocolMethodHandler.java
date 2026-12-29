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
package io.repsy.protocols.ruby.protocol.handlers;

import io.repsy.libs.protocol.router.PathParser;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.protocols.ruby.protocol.RubyProtocolProvider;
import io.repsy.protocols.ruby.protocol.facades.contracts.RubyProtocolFacade;
import io.repsy.protocols.ruby.shared.proxy.RubyVersionsIndex;
import io.repsy.protocols.shared.handlers.AbstractFacadeProtocolMethodHandler;
import io.repsy.protocols.shared.handlers.HandlerRoute;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

public abstract class AbstractRubyCompactIndexVersionsProtocolMethodHandler
    extends AbstractFacadeProtocolMethodHandler<RubyProtocolFacade> {

  private static final String VERSIONS_PATH = "/versions";

  protected AbstractRubyCompactIndexVersionsProtocolMethodHandler(
      final PathParser basePathParser,
      final RubyProtocolFacade facade,
      final RubyProtocolProvider provider) {

    super(
        HandlerRoute.read(HttpMethod.GET).path(VERSIONS_PATH::equals).head(),
        basePathParser,
        facade,
        provider);
  }

  @Override
  public ResponseEntity<Object> handle(
      final ProtocolContext context,
      final HttpServletRequest request,
      final HttpServletResponse response)
      throws IOException {
    final var proxyIndex = this.facade.findProxyVersionsIndex(context);
    if (proxyIndex.isPresent()) {
      return answer(proxyIndex.get());
    }
    final var body = this.facade.getVersionsIndex(context);
    return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(body);
  }

  /** With the digests of the file Spring answers {@code If-None-Match} and {@code Range} itself. */
  private static ResponseEntity<Object> answer(final RubyVersionsIndex index) {
    final var ok = ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN);
    final var digests = index.digests();
    if (digests != null) {
      ok.eTag('"' + digests.md5() + '"')
          .header("Repr-Digest", "sha-256=:" + digests.sha256() + ":");
    }
    return ok.body(index.content());
  }

  /** The headers of the {@code GET}; the index always exists and is not built. */
  @Override
  public ResponseEntity<Object> handleHead(
      final ProtocolContext context,
      final HttpServletRequest request,
      final HttpServletResponse response) {

    return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).build();
  }
}
