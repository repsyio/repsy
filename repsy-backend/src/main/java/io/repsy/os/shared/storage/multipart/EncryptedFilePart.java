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

import io.repsy.protocols.shared.storage.EncryptedTempFile;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

/**
 * A part with a file name, an uploaded file. Its bytes are in an {@link EncryptedTempFile}: on disk
 * they are ciphertext under a key held in memory only, and {@link #delete()} removes the file.
 */
final class EncryptedFilePart extends MultipartPart {

  private final String submittedFileName;
  private final EncryptedTempFile file;
  private final long size;

  EncryptedFilePart(
      final String name,
      final String submittedFileName,
      final Map<String, List<String>> headers,
      final EncryptedTempFile file,
      final long size) {
    super(name, headers);
    this.submittedFileName = submittedFileName;
    this.file = file;
    this.size = size;
  }

  @Override
  public String getSubmittedFileName() {
    return this.submittedFileName;
  }

  @Override
  public InputStream getInputStream() throws IOException {
    return this.file.openInputStream();
  }

  @Override
  public long getSize() {
    return this.size;
  }

  @Override
  public void delete() {
    this.file.close();
  }
}
