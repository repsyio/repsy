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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A part without a file name, a form field, held in memory. All of them together are bounded by
 * {@link MultipartLimits#maxFormFieldsSize()}.
 */
final class FormFieldPart extends MultipartPart {

  private final byte[] value;

  FormFieldPart(final String name, final Map<String, List<String>> headers, final byte[] value) {
    super(name, headers);
    this.value = value.clone();
  }

  /** The value as text, in the character encoding of the request. */
  String value(final Charset charset) {
    return new String(this.value, charset);
  }

  /** None: a form field has no file name. */
  @Override
  public @Nullable String getSubmittedFileName() {
    return null;
  }

  @Override
  public InputStream getInputStream() {
    return new ByteArrayInputStream(this.value);
  }

  @Override
  public long getSize() {
    return this.value.length;
  }

  @Override
  public void delete() {
    // held in memory only: nothing to delete
  }
}
