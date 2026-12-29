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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.protocol.router.PathParser;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.libs.storage.core.dtos.RelativePath;
import io.repsy.protocols.helm.protocol.HelmProtocolProvider;
import io.repsy.protocols.helm.protocol.facades.HelmProtocolFacade;
import io.repsy.protocols.helm.shared.index.dtos.HelmIndexInfo;
import io.repsy.protocols.shared.repo.dtos.BaseRepoInfo;
import io.repsy.protocols.shared.utils.BaseUrlParserProperties;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@ExtendWith(MockitoExtension.class)
@DisplayName("The HEAD of a classic Helm chart and index (RPS-2996)")
class HelmClassicHeadTest {

  private static final String FILENAME = "web-1.0.0.tgz";
  private static final HelmIndexInfo OWN =
      HelmIndexInfo.builder().apiVersion("v1").entries(Map.of()).generated("now").build();

  @Mock private PathParser pathParser;
  @Mock private HelmProtocolFacade<UUID> facade;
  @Mock private HelmProtocolProvider provider;

  private final ProtocolContext context = new ProtocolContext();
  private final MockHttpServletRequest request = new MockHttpServletRequest();
  private final MockHttpServletResponse response = new MockHttpServletResponse();

  @BeforeEach
  void setUp() {
    this.context.addProperty(
        "urlProperties",
        BaseUrlParserProperties.<UUID, BaseRepoInfo<UUID>>builder()
            .repoName("charts")
            .relativePath(new RelativePath("/charts/" + FILENAME))
            .repoInfo(new BaseRepoInfo<>())
            .build());
  }

  private <T> T handler(final Class<T> type) {
    return mock(
        type,
        withSettings()
            .useConstructor(this.pathParser, this.facade, this.provider)
            .defaultAnswer(CALLS_REAL_METHODS));
  }

  private ResponseEntity<Object> headChart() throws IOException {
    return this.handler(AbstractHelmChartPullProtocolMethodHandler.class)
        .handleHead(this.context, this.request, this.response);
  }

  @Test
  @DisplayName("both routes answer HEAD")
  void routes() {
    assertThat(this.handler(AbstractHelmChartPullProtocolMethodHandler.class).answersHead())
        .isTrue();
    assertThat(this.handler(AbstractHelmIndexPullProtocolMethodHandler.class).answersHead())
        .isTrue();
  }

  @Test
  @DisplayName("a chart is measured, not opened")
  void chart() throws IOException {
    when(this.facade.getChartLength(this.context, FILENAME)).thenReturn(3L, -1L);

    final var known = this.headChart();
    final var unknown = this.headChart();

    assertThat(known.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(known.getBody()).isNull();
    assertThat(known.getHeaders().getContentLength()).isEqualTo(3);
    assertThat(known.getHeaders().getFirst("Content-Disposition")).contains(FILENAME);
    assertThat(unknown.getHeaders().getContentLength()).isEqualTo(-1);
    verify(this.facade, never()).getChart(any(), any());
  }

  @Test
  @DisplayName("a chart that is not there is not found")
  void missingChart() throws IOException {
    when(this.facade.getChartLength(this.context, FILENAME))
        .thenThrow(new ItemNotFoundException("chartNotFound"));

    assertThatThrownBy(this::headChart).isInstanceOf(ItemNotFoundException.class);
  }

  @Test
  @DisplayName("the merged index is closed unread by HEAD and is the body of GET")
  void mergedIndex() throws Exception {
    final var content = mock(InputStream.class);
    final Resource merged = new InputStreamResource(content);
    final var handler = this.handler(AbstractHelmIndexPullProtocolMethodHandler.class);
    when(this.facade.generateIndex(this.context)).thenReturn(OWN);
    when(this.facade.findMergedIndex(this.context, OWN)).thenReturn(Optional.of(merged));

    final var get = handler.handle(this.context, this.request, this.response);
    final var head = handler.handleHead(this.context, this.request, this.response);

    assertThat(get.getBody()).isSameAs(merged);
    assertThat(head.getBody()).isNull();
    assertThat(head.getHeaders().getFirst("Content-Type")).isEqualTo("application/yaml");
    verify(content).close();
  }

  @Test
  @DisplayName("without an upstream the index is that of the repository")
  void ownIndex() throws Exception {
    final var handler = this.handler(AbstractHelmIndexPullProtocolMethodHandler.class);
    when(this.facade.generateIndex(this.context)).thenReturn(OWN);
    when(this.facade.findMergedIndex(this.context, OWN)).thenReturn(Optional.empty());

    final var get = handler.handle(this.context, this.request, this.response);
    final var head = handler.handleHead(this.context, this.request, this.response);

    assertThat(String.valueOf(get.getBody())).contains("apiVersion: v1", "entries: {}");
    assertThat(head.getStatusCode()).isEqualTo(HttpStatus.OK);
  }
}
