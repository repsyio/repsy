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
package io.repsy.os.shared.storage.multipart;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartHttpServletRequest;
import org.springframework.util.unit.DataSize;

@DisplayName("Encrypted multipart filter (RPS-2973)")
class EncryptedMultipartFilterTest {

  private static final String BOUNDARY = "filter-boundary";

  private final EncryptedMultipartFilter filter =
      new EncryptedMultipartFilter(
          DataSize.ofKilobytes(64),
          DataSize.ofKilobytes(64),
          10,
          DataSize.ofBytes(512),
          DataSize.ofKilobytes(2));

  /** Runs the filter and returns the request the rest of the chain saw. */
  private HttpServletRequest run(
      final HttpServletRequest request, final AtomicReference<Path> spooled) throws Exception {
    final var seen = new AtomicReference<HttpServletRequest>();
    final var chain =
        new MockFilterChain() {
          @Override
          public void doFilter(
              final jakarta.servlet.ServletRequest req, final jakarta.servlet.ServletResponse res)
              throws IOException {
            final var http = (HttpServletRequest) req;
            seen.set(http);
            spooled.set(spoolOf(http));
          }
        };

    this.filter.doFilter(request, new MockHttpServletResponse(), chain);
    return seen.get();
  }

  /** The file behind the {@code content} part, found by its prefix in the temporary directory. */
  private static Path spoolOf(final HttpServletRequest request) throws IOException {
    if (!(request instanceof EncryptedMultipartRequest)) {
      return Path.of("none");
    }
    try {
      final Part part = request.getPart("content");
      assertThat(part).isNotNull();
    } catch (final jakarta.servlet.ServletException e) {
      throw new IOException(e);
    }
    try (var list = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
      return list.filter(
              f -> f.getFileName().toString().startsWith(EncryptedMultipartParser.TEMP_FILE_PREFIX))
          .filter(f -> f.toFile().length() == 5)
          .findFirst()
          .orElseThrow();
    }
  }

  @Test
  @DisplayName("hands a multipart request on wrapped and deletes its files afterwards")
  void wrapsMultipart() throws Exception {
    final var request = new MockHttpServletRequest("POST", "/repo/api/charts");
    request.setContentType("Multipart/Form-Data; boundary=" + BOUNDARY);
    request.setContent(
        ("--"
                + BOUNDARY
                + "\r\nContent-Disposition: form-data; name=\"content\";"
                + " filename=\"c.tgz\"\r\n\r\nhello\r\n--"
                + BOUNDARY
                + "--\r\n")
            .getBytes(UTF_8));
    final var spooled = new AtomicReference<Path>();

    assertThat(this.run(request, spooled)).isInstanceOf(EncryptedMultipartRequest.class);
    assertThat(spooled.get()).doesNotExist();
  }

  @Test
  @DisplayName("leaves a request that is not multipart as it is")
  void leavesOtherRequests() throws Exception {
    final var request = new MockHttpServletRequest("PUT", "/repo/file.jar");
    request.setContentType("application/octet-stream");

    assertThat(this.run(request, new AtomicReference<>())).isSameAs(request);
  }

  @Test
  @DisplayName("leaves a request without a content type as it is")
  void leavesRequestsWithoutContentType() throws Exception {
    final var request = new MockHttpServletRequest("GET", "/repo/file.jar");

    assertThat(this.run(request, new AtomicReference<>())).isSameAs(request);
  }

  @Test
  @DisplayName("leaves a request that is already parsed as it is")
  void leavesParsedRequests() throws Exception {
    final var request = new MockMultipartHttpServletRequest();
    request.setContentType("multipart/form-data; boundary=" + BOUNDARY);

    assertThat(this.run(request, new AtomicReference<>())).isSameAs(request);
  }
}
