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
package io.repsy.protocols.nuget.protocol.handlers;

import static io.repsy.protocols.nuget.NuGetTestContexts.context;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.protocol.router.PathParser;
import io.repsy.protocols.nuget.protocol.NuGetProtocolProvider;
import io.repsy.protocols.nuget.protocol.facades.contracts.NuGetProtocolFacade;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@ExtendWith(MockitoExtension.class)
@DisplayName("The registration routes for a package only an upstream has")
class NuGetUpstreamRegistrationHandlerTest {

  private static final String BASE_URL = "http://host/nuget";
  private static final String INDEX = "/v3/registration/demo/index.json";
  private static final String PAGE = "/v3/registration/demo/page/3.json";
  private static final String LEAF = "/v3/registration/demo/1.0.0.json";

  @Mock private PathParser basePathParser;
  @Mock private NuGetProtocolFacade facade;
  @Mock private NuGetProtocolProvider provider;

  private final ObjectNode document = JsonNodeFactory.instance.objectNode();

  @BeforeEach
  void setUp() {
    lenient()
        .when(this.facade.getRegistrationIndex(any(), any()))
        .thenThrow(new ItemNotFoundException("packageNotFound"));
    lenient()
        .when(this.facade.getRegistrationLeaf(any(), any()))
        .thenThrow(new IllegalArgumentException("no such version"));
  }

  private AbstractNuGetRegistrationProtocolMethodHandler handler(final boolean index) {
    return new NuGetHeadFallbackTest.TestRegistration(
        this.basePathParser, this.facade, this.provider, (_, _) -> BASE_URL, index);
  }

  private static MockHttpServletRequest request(final String path) {
    final var request = new MockHttpServletRequest("GET", "/nuget" + path);
    request.setServletPath("/nuget" + path);
    return request;
  }

  private ResponseEntity<Object> get(final String path, final boolean index) throws Exception {
    return this.handler(index).handle(context(path), request(path), new MockHttpServletResponse());
  }

  private HttpStatus head(final String path, final boolean index) throws Exception {
    final var response =
        this.handler(index).handleHead(context(path), request(path), new MockHttpServletResponse());
    return (HttpStatus) response.getStatusCode();
  }

  @Test
  @DisplayName("the index and the leaf are asked for after the repository answered not found")
  void indexAndLeaf() throws Exception {
    when(this.facade.findUpstreamRegistrationIndex(any(), eq(BASE_URL)))
        .thenReturn(Optional.of(this.document));
    when(this.facade.findUpstreamRegistrationLeaf(any(), eq(BASE_URL)))
        .thenReturn(Optional.of(this.document));

    assertThat(this.get(INDEX, true).getBody()).isSameAs(this.document);
    assertThat(this.get(LEAF, false).getBody()).isSameAs(this.document);
    assertThat(this.head(INDEX, true)).isEqualTo(HttpStatus.OK);
    assertThat(this.head(LEAF, false)).isEqualTo(HttpStatus.OK);
  }

  @Test
  @DisplayName("a page is found by its number and never in the repository itself")
  void page() throws Exception {
    when(this.facade.findUpstreamRegistrationPage(any(), eq(3), eq(BASE_URL)))
        .thenReturn(Optional.of(this.document));

    assertThat(this.get(PAGE, true).getBody()).isSameAs(this.document);
    verify(this.facade, never()).getRegistrationIndex(any(), any());
  }

  @Test
  @DisplayName("what no upstream has is 404")
  void missing() throws Exception {
    assertThat(this.get(INDEX, true).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(this.get(PAGE, true).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(this.head(LEAF, false)).isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  @DisplayName("only the handler of the index takes the route of a page")
  void route() {
    final var request = request(PAGE);
    when(this.basePathParser.parse(request)).thenReturn(Optional.of(context(PAGE)));

    assertThat(this.handler(true).getPathParser().parse(request)).isPresent();
    assertThat(this.handler(false).getPathParser().parse(request)).isEmpty();
  }
}
