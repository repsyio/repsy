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

import jakarta.servlet.http.Part;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A part read by {@link EncryptedMultipartParser}: its name, its headers and, for a file, the name
 * the client gave it. Nothing of it is ever written out in plaintext, so {@link #write(String)}
 * refuses.
 */
abstract class MultipartPart implements Part {

  private final String name;

  /** The headers of the part, by their lower-case name. */
  private final Map<String, List<String>> headers;

  MultipartPart(final String name, final Map<String, List<String>> headers) {
    this.name = name;
    this.headers = Map.copyOf(headers);
  }

  @Override
  public String getName() {
    return this.name;
  }

  @Override
  public @Nullable String getContentType() {
    return this.getHeader("content-type");
  }

  @Override
  public @Nullable String getHeader(final String headerName) {
    final var values = this.getHeaders(headerName);
    return values.isEmpty() ? null : values.iterator().next();
  }

  @Override
  public Collection<String> getHeaders(final String headerName) {
    return this.headers.getOrDefault(headerName.toLowerCase(Locale.ROOT), List.of());
  }

  @Override
  public Collection<String> getHeaderNames() {
    return this.headers.keySet();
  }

  /** Deletes what the part holds; it cannot fail. */
  @Override
  public abstract void delete();

  /** Refuses: the servlet container would write the part to {@code fileName} in plaintext. */
  @Override
  public void write(final String fileName) throws IOException {
    throw new IOException("An upload part is not written out in plaintext: read its stream");
  }
}
