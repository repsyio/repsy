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

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.Part;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A multipart request whose parts {@link EncryptedMultipartParser} reads, so the servlet container
 * never parses it itself: its parse writes every part to its temporary directory in plaintext. The
 * parts are read on first use, like the container does, and the parameters are the query string's
 * followed by the form fields, again like the container.
 *
 * <p>One request is served by one thread, so the fields need no synchronisation.
 */
final class EncryptedMultipartRequest extends HttpServletRequestWrapper implements Closeable {

  private final MultipartLimits limits;
  private @Nullable List<MultipartPart> parts;
  private @Nullable Exception failure;

  EncryptedMultipartRequest(final HttpServletRequest request, final MultipartLimits limits) {
    super(request);
    this.limits = limits;
  }

  @Override
  public Collection<Part> getParts() throws IOException, ServletException {
    return Collections.unmodifiableList(this.parts());
  }

  @Override
  public @Nullable Part getPart(final String name) throws IOException, ServletException {
    return this.parts().stream().filter(p -> p.getName().equals(name)).findFirst().orElse(null);
  }

  @Override
  public @Nullable String getParameter(final String name) {
    final var values = this.parameters().get(name);
    return values == null ? null : values[0];
  }

  @Override
  public Map<String, String[]> getParameterMap() {
    return Collections.unmodifiableMap(this.parameters());
  }

  @Override
  public Enumeration<String> getParameterNames() {
    return Collections.enumeration(this.parameters().keySet());
  }

  @Override
  public String @Nullable [] getParameterValues(final String name) {
    return this.parameters().get(name);
  }

  /** Deletes the files of the parts. */
  @Override
  public void close() {
    final var read = this.parts;

    if (read != null) {
      read.forEach(MultipartPart::delete);
    }
  }

  /** The parts, read on the first call; a failure is remembered and thrown again. */
  private List<MultipartPart> parts() throws IOException, ServletException {
    final var read = this.parts;

    if (read != null) {
      return read;
    }

    final var earlier = this.failure;

    if (earlier != null) {
      throw rethrown(earlier);
    }

    try {
      final var parsed = EncryptedMultipartParser.parse(this.container(), this.limits);
      this.parts = parsed;
      return parsed;
    } catch (final IOException | ServletException | RuntimeException e) {
      this.failure = e;
      throw e;
    }
  }

  /**
   * The query string's parameters followed by the form fields. The body is read first: once it is,
   * the container parses only the query string, and never the body to its own disk.
   */
  private Map<String, String[]> parameters() {
    final List<MultipartPart> read;

    try {
      read = this.parts();
    } catch (final IOException | ServletException e) {
      throw new IllegalStateException(e);
    }

    final var merged = new LinkedHashMap<>(super.getParameterMap());
    final var charset = this.charset();

    for (final var part : read) {
      if (part instanceof final FormFieldPart field) {
        merged.merge(
            field.getName(),
            new String[] {field.value(charset)},
            EncryptedMultipartRequest::concat);
      }
    }
    return merged;
  }

  private HttpServletRequest container() {
    return (HttpServletRequest) this.getRequest();
  }

  private Charset charset() {
    final var encoding = this.getCharacterEncoding();
    return encoding == null ? UTF_8 : Charset.forName(encoding);
  }

  private static String[] concat(final String[] first, final String[] second) {
    final var both = new String[first.length + second.length];
    System.arraycopy(first, 0, both, 0, first.length);
    System.arraycopy(second, 0, both, first.length, second.length);
    return both;
  }

  private static RuntimeException rethrown(final Exception failure)
      throws IOException, ServletException {
    if (failure instanceof final IOException e) {
      throw e;
    }
    if (failure instanceof final ServletException e) {
      throw e;
    }
    return (RuntimeException) failure;
  }
}
