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
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.tomcat.util.http.fileupload.FileItemHeaders;
import org.apache.tomcat.util.http.fileupload.FileItemStream;
import org.apache.tomcat.util.http.fileupload.FileUpload;
import org.apache.tomcat.util.http.fileupload.FileUploadException;
import org.apache.tomcat.util.http.fileupload.InvalidFileNameException;
import org.apache.tomcat.util.http.fileupload.impl.FileCountLimitExceededException;
import org.apache.tomcat.util.http.fileupload.impl.FileUploadIOException;
import org.apache.tomcat.util.http.fileupload.impl.InvalidContentTypeException;
import org.apache.tomcat.util.http.fileupload.impl.SizeException;
import org.apache.tomcat.util.http.fileupload.servlet.ServletRequestContext;
import org.jspecify.annotations.Nullable;

/**
 * Reads the parts of a multipart request as they stream in, with the parser the servlet container
 * uses itself, but without its disk spill: a file goes straight into an {@link EncryptedTempFile},
 * and a form field stays in memory (RPS-2973).
 *
 * <p>The limits and the failures are the container's ({@code Request#parseParts} of Tomcat): a
 * part, a request or a part count over its limit is an {@link IllegalStateException}, which Spring
 * turns into {@code MaxUploadSizeExceededException} (413); a request that is not multipart, or a
 * file name the parser refuses, is a {@link ServletException}; anything else an {@link
 * IOException}.
 */
final class EncryptedMultipartParser {

  /** The prefix of the temporary file of every uploaded file. */
  static final String TEMP_FILE_PREFIX = "repsy-multipart-";

  private static final String ATTACHMENT = "attachment";

  private EncryptedMultipartParser() {}

  /**
   * Reads every part of {@code request}. On a failure the files read so far are deleted.
   *
   * @return The parts, in the order of the request; the caller deletes them
   */
  static List<MultipartPart> parse(final HttpServletRequest request, final MultipartLimits limits)
      throws IOException, ServletException {

    final var parts = new ArrayList<MultipartPart>();

    try {
      readAll(request, limits, parts);
      return parts;
    } catch (final InvalidContentTypeException | InvalidFileNameException e) {
      deleteAll(parts);
      throw new ServletException(e);
    } catch (final FileUploadIOException e) {
      deleteAll(parts);
      throw containerFailure(e.getCause());
    } catch (final FileUploadException e) {
      deleteAll(parts);
      throw containerFailure(e);
    } catch (final IOException | RuntimeException e) {
      deleteAll(parts);
      throw e;
    }
  }

  private static void readAll(
      final HttpServletRequest request,
      final MultipartLimits limits,
      final List<MultipartPart> into)
      throws FileUploadException, IOException {

    final var upload = new FileUpload();
    upload.setSizeMax(limits.maxRequestSize());
    upload.setFileSizeMax(limits.maxFileSize());
    upload.setPartHeaderSizeMax(limits.maxPartHeaderSize());

    final var items = upload.getItemIterator(new ServletRequestContext(request));
    final var fields = new FieldBudget(limits.maxFormFieldsSize());

    while (items.hasNext()) {
      if (into.size() == limits.maxPartCount()) {
        throw new FileCountLimitExceededException(ATTACHMENT, limits.maxPartCount());
      }
      into.add(read(items.next(), fields));
    }
  }

  private static MultipartPart read(final FileItemStream item, final FieldBudget fields)
      throws IOException {

    final var headers = headersOf(item.getHeaders());
    final var fileName = item.getName();

    try (final var in = item.openStream()) {
      return fileName == null
          ? new FormFieldPart(item.getFieldName(), headers, fields.take(in))
          : spool(item.getFieldName(), fileName, headers, in);
    }
  }

  private static EncryptedFilePart spool(
      final String name,
      final String fileName,
      final Map<String, List<String>> headers,
      final InputStream in)
      throws IOException {

    final var file = EncryptedTempFile.create(null, TEMP_FILE_PREFIX);

    try {
      final long size;

      try (final var out = file.openOutputStream()) {
        size = in.transferTo(out);
      }
      return new EncryptedFilePart(name, fileName, headers, file, size);
    } catch (final IOException | RuntimeException e) {
      file.close();
      throw e;
    }
  }

  private static Map<String, List<String>> headersOf(final FileItemHeaders headers) {
    final var byName = new LinkedHashMap<String, List<String>>();

    for (final var names = headers.getHeaderNames(); names.hasNext(); ) {
      final var name = names.next();
      final var values = new ArrayList<String>();
      headers.getHeaders(name).forEachRemaining(values::add);
      byName.put(name.toLowerCase(Locale.ROOT), List.copyOf(values));
    }
    return byName;
  }

  /** A limit is the container's 413; anything else a failure to read the request. */
  private static IOException containerFailure(final @Nullable Throwable failure) {
    if (failure instanceof SizeException || failure instanceof FileCountLimitExceededException) {
      throw new IllegalStateException(failure);
    }
    return new IOException(failure);
  }

  private static void deleteAll(final List<MultipartPart> parts) {
    parts.forEach(MultipartPart::delete);
  }

  /** What is left of {@link MultipartLimits#maxFormFieldsSize()} for the fields still to come. */
  private static final class FieldBudget {

    /** The largest array a Java runtime can allocate, less a margin. */
    private static final long MAX_ARRAY = Integer.MAX_VALUE - 8L;

    private long remaining;

    FieldBudget(final long max) {
      this.remaining = max < 0 ? MAX_ARRAY : max;
    }

    /** Reads a field whole; one byte past the budget is the container's 413. */
    byte[] take(final InputStream in) throws IOException {
      final var value = in.readNBytes((int) Math.min(this.remaining + 1, MAX_ARRAY));

      if (value.length > this.remaining) {
        throw new IllegalStateException(
            "The form fields of the request exceed the maximum size of %d bytes"
                .formatted(this.remaining));
      }
      this.remaining -= value.length;
      return value;
    }
  }
}
