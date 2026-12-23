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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.ServletException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

@DisplayName("Encrypted multipart request (RPS-2973)")
class EncryptedMultipartRequestTest {

  private static final String BOUNDARY = "repsy-boundary";
  private static final MultipartLimits LIMITS = new MultipartLimits(4096, 8192, 5, 512, 256);

  private final byte[] secret = ("plaintext-" + UUID.randomUUID()).repeat(40).getBytes(UTF_8);

  private static Path tempDir() {
    return Path.of(System.getProperty("java.io.tmpdir"));
  }

  private static List<Path> spoolFiles() throws IOException {
    try (Stream<Path> list = Files.list(tempDir())) {
      return list.filter(
              f -> f.getFileName().toString().startsWith(EncryptedMultipartParser.TEMP_FILE_PREFIX))
          .toList();
    }
  }

  private static boolean contains(final byte[] haystack, final byte[] needle) {
    for (int i = 0; i + needle.length <= haystack.length; i++) {
      if (Arrays.equals(haystack, i, i + needle.length, needle, 0, needle.length)) {
        return true;
      }
    }
    return false;
  }

  /** A multipart body from (name, file name or null, content) triples. */
  private static byte[] body(final Object... parts) throws IOException {
    final var out = new ByteArrayOutputStream();

    for (int i = 0; i < parts.length; i += 3) {
      final var fileName = parts[i + 1] == null ? "" : "; filename=\"" + parts[i + 1] + "\"";
      out.write(
          ("--"
                  + BOUNDARY
                  + "\r\nContent-Disposition: form-data; name=\""
                  + parts[i]
                  + "\""
                  + fileName
                  + "\r\nContent-Type: application/octet-stream\r\n\r\n")
              .getBytes(UTF_8));
      out.write((byte[]) parts[i + 2]);
      out.write("\r\n".getBytes(UTF_8));
    }
    out.write(("--" + BOUNDARY + "--\r\n").getBytes(UTF_8));
    return out.toByteArray();
  }

  private static MockHttpServletRequest request(final byte[] body) {
    final var request = new MockHttpServletRequest("POST", "/repo/legacy");
    request.setContentType("multipart/form-data; boundary=" + BOUNDARY);
    request.setCharacterEncoding("UTF-8");
    request.setContent(body);
    return request;
  }

  private static EncryptedMultipartRequest wrap(final MockHttpServletRequest request) {
    return new EncryptedMultipartRequest(request, LIMITS);
  }

  @Test
  @DisplayName("keeps a file encrypted on disk, serves it back and deletes it on close")
  void fileIsEncryptedOnDisk() throws Exception {
    final var before = spoolFiles();
    final var created = new ArrayList<Path>();

    try (final var request = wrap(request(body("content", "pkg.whl", this.secret)))) {
      final var part = request.getPart("content");

      assertThat(part).isNotNull();
      created.addAll(spoolFiles());
      created.removeAll(before);
      assertThat(created).hasSize(1);
      assertThat(Files.readAllBytes(created.getFirst())).hasSize(this.secret.length);
      assertThat(contains(Files.readAllBytes(created.getFirst()), this.secret)).isFalse();

      try (final var in = part.getInputStream()) {
        assertThat(in.readAllBytes()).isEqualTo(this.secret);
      }
      assertThat(part.getSize()).isEqualTo(this.secret.length);
      assertThat(part.getSubmittedFileName()).isEqualTo("pkg.whl");
      assertThat(part.getContentType()).isEqualTo("application/octet-stream");
      assertThat(part.getHeaders("Content-Type")).containsExactly("application/octet-stream");
      assertThat(part.getHeader("x-missing")).isNull();
      assertThat(part.getHeaderNames()).contains("content-disposition", "content-type");
      assertThatThrownBy(() -> part.write("copy.whl")).isInstanceOf(IOException.class);
      assertThat(request.getPart("other")).isNull();
    }
    assertThat(created).noneMatch(Files::exists);
  }

  @Test
  @DisplayName("answers the form fields after the query string's parameters")
  void parametersMergeQueryAndFields() throws Exception {
    final var raw =
        request(
            body(
                "name",
                null,
                "demo".getBytes(UTF_8),
                "classifiers",
                null,
                "a".getBytes(UTF_8),
                "classifiers",
                null,
                "b".getBytes(UTF_8)));
    raw.addParameter("classifiers", "query");

    try (final var request = wrap(raw)) {
      assertThat(request.getParameter("name")).isEqualTo("demo");
      assertThat(request.getParameter("missing")).isNull();
      assertThat(request.getParameterValues("classifiers")).containsExactly("query", "a", "b");
      assertThat(Collections.list(request.getParameterNames()))
          .containsExactly("classifiers", "name");
      assertThat(request.getParameterMap()).containsKeys("name", "classifiers");

      final var field = request.getPart("name");
      assertThat(field).isNotNull();
      assertThat(field.getSubmittedFileName()).isNull();
      assertThat(field.getSize()).isEqualTo(4);
      try (final var in = field.getInputStream()) {
        assertThat(in.readAllBytes()).isEqualTo("demo".getBytes(UTF_8));
      }
      field.delete();
      assertThat(request.getParts()).hasSize(3);
    }
  }

  @Test
  @DisplayName("reads the fields as UTF-8 when the request names no encoding")
  void defaultsToUtf8() throws IOException {
    final var raw = request(body("summary", null, "çağ".getBytes(UTF_8)));
    raw.setCharacterEncoding((String) null);

    try (final var request = wrap(raw)) {
      assertThat(request.getParameter("summary")).isEqualTo("çağ");
    }
  }

  @Test
  @DisplayName("refuses a file over the part limit, as the container would, and keeps no file")
  void refusesALargeFile() throws IOException {
    final var before = spoolFiles();

    try (final var request = wrap(request(body("content", "big.whl", new byte[5000])))) {
      assertThatThrownBy(request::getParts)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("exceeds");
    }
    assertThat(spoolFiles()).containsExactlyInAnyOrderElementsOf(before);
  }

  @Test
  @DisplayName("refuses a request over the request limit")
  void refusesALargeRequest() throws IOException {
    final var request =
        wrap(
            request(
                body(
                    "a",
                    "a.bin",
                    new byte[3000],
                    "b",
                    "b.bin",
                    new byte[3000],
                    "c",
                    "c.bin",
                    new byte[3000])));

    assertThatThrownBy(request::getParts).isInstanceOf(IllegalStateException.class);
    request.close();
  }

  @Test
  @DisplayName("refuses more parts than the part count allows")
  void refusesTooManyParts() throws IOException {
    final var field = "x".getBytes(UTF_8);
    final var request =
        wrap(
            request(
                body(
                    "a", null, field, "b", null, field, "c", null, field, "d", null, field, "e",
                    null, field, "f", null, field)));

    assertThatThrownBy(request::getParts)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("attachment");
    request.close();
  }

  @Test
  @DisplayName("refuses form fields over the form size, and remembers the failure")
  void refusesLargeFields() throws IOException {
    final var request = wrap(request(body("description", null, new byte[300])));

    final var first = catchFailure(request);
    assertThat(first).isInstanceOf(IllegalStateException.class).hasMessageContaining("exceed");
    assertThat(catchFailure(request)).isSameAs(first);
    assertThatThrownBy(() -> request.getParameter("description"))
        .isInstanceOf(IllegalStateException.class);
    request.close();
  }

  @Test
  @DisplayName("takes a negative form size as no limit")
  void negativeFormSizeIsUnlimited() throws IOException {
    final var raw = request(body("description", null, new byte[300]));

    try (final var request =
        new EncryptedMultipartRequest(raw, new MultipartLimits(-1, -1, -1, 512, -1))) {
      assertThat(request.getParameter("description")).hasSize(300);
    }
  }

  @Test
  @DisplayName("answers a body without a boundary with an I/O failure, also to the parameters")
  void missingBoundaryIsAnIoFailure() throws IOException {
    final var raw = request(body("a", null, "x".getBytes(UTF_8)));
    raw.setContentType("multipart/form-data");
    final var request = wrap(raw);

    assertThat(catchFailure(request)).isInstanceOf(IOException.class);
    assertThat(catchFailure(request)).isInstanceOf(IOException.class);
    assertThatThrownBy(() -> request.getParameter("a"))
        .isInstanceOf(IllegalStateException.class)
        .hasCauseInstanceOf(IOException.class);
    request.close();
  }

  @Test
  @DisplayName("answers a body that is not multipart with a servlet failure")
  void notMultipartIsAServletFailure() throws IOException {
    final var raw = request("{}".getBytes(UTF_8));
    raw.setContentType("application/json");
    final var request = wrap(raw);

    assertThat(catchFailure(request)).isInstanceOf(ServletException.class);
    assertThat(catchFailure(request)).isInstanceOf(ServletException.class);
    request.close();
  }

  @Test
  @DisplayName("answers a body cut off mid-part with an I/O failure")
  void truncatedBodyIsAnIoFailure() throws IOException {
    final var whole = body("content", "pkg.whl", this.secret);
    final var request = wrap(request(Arrays.copyOf(whole, whole.length / 2)));

    assertThat(catchFailure(request)).isInstanceOf(IOException.class);
    request.close();
  }

  private static Exception catchFailure(final EncryptedMultipartRequest request) {
    try {
      final var parts = request.getParts();
      throw new AssertionError("parsed " + parts.size() + " parts");
    } catch (final IOException | ServletException | RuntimeException e) {
      return e;
    }
  }
}
