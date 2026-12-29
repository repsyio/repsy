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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.repsy.libs.protocol.router.PathParser;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.protocols.ruby.protocol.RubyProtocolProvider;
import io.repsy.protocols.ruby.protocol.facades.contracts.RubyProtocolFacade;
import io.repsy.protocols.ruby.shared.proxy.RubyVersionsIndex;
import java.io.IOException;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("GET /versions of a RubyGems repository")
class AbstractRubyCompactIndexVersionsProtocolMethodHandlerTest {

  private static final ByteArrayResource CONTENT = new ByteArrayResource(new byte[] {1});

  private final RubyProtocolFacade facade = mock();
  private final ProtocolContext context = mock();
  private final AbstractRubyCompactIndexVersionsProtocolMethodHandler handler =
      new AbstractRubyCompactIndexVersionsProtocolMethodHandler(
          mock(PathParser.class), this.facade, mock(RubyProtocolProvider.class)) {};

  private ResponseEntity<Object> get(final @Nullable RubyVersionsIndex index) throws IOException {
    when(this.facade.findProxyVersionsIndex(this.context)).thenReturn(Optional.ofNullable(index));
    return this.handler.handle(
        this.context, new MockHttpServletRequest(), new MockHttpServletResponse());
  }

  @Test
  @DisplayName("answers the digests of a file that is known")
  void withDigests() throws IOException {
    final var answer =
        this.get(new RubyVersionsIndex(CONTENT, new RubyVersionsIndex.Digests("m5", "s2=")));

    assertThat(answer.getBody()).isEqualTo(CONTENT);
    assertThat(answer.getHeaders().getETag()).isEqualTo("\"m5\"");
    assertThat(answer.getHeaders().getFirst("Repr-Digest")).isEqualTo("sha-256=:s2=:");
  }

  @Test
  @DisplayName("answers none for a file that is still arriving")
  void withoutDigests() throws IOException {
    final var answer = this.get(new RubyVersionsIndex(CONTENT, null));

    assertThat(answer.getBody()).isEqualTo(CONTENT);
    assertThat(answer.getHeaders().getETag()).isNull();
    assertThat(answer.getHeaders().getFirst("Repr-Digest")).isNull();
  }

  @Test
  @DisplayName("answers the gems of the repository when there is no upstream")
  void withoutProxy() throws IOException {
    when(this.facade.getVersionsIndex(this.context)).thenReturn("own");

    assertThat(this.get(null).getBody()).isEqualTo("own");
  }
}
