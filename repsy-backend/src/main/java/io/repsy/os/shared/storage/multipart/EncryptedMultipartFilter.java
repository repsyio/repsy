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

import io.repsy.os.shared.storage.configs.StorageEncryptionConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.multipart.MultipartHttpServletRequest;

/**
 * Keeps the parts of a multipart upload (a NuGet push, a PyPI upload, a classic Helm chart push)
 * off the disk in plaintext while the storage encryption is on (RPS-2973).
 *
 * <p>The servlet container parses a multipart request itself on the first {@code getParts()} or
 * {@code getParameter()}, and with {@code spring.servlet.multipart.file-size-threshold} at 0 it
 * writes every part to its temporary directory in plaintext before any handler runs. This filter
 * hands the rest of the chain an {@link EncryptedMultipartRequest} instead, which answers those
 * calls from {@link EncryptedMultipartParser}: files in an encrypted temporary file, form fields in
 * memory, with the same limits and the same 413. It runs first, so nothing reaches the container's
 * own parse, and it deletes the files when the request is done.
 */
@Component
@Conditional(StorageEncryptionConfig.EnabledCondition.class)
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class EncryptedMultipartFilter extends OncePerRequestFilter {

  private static final String MULTIPART = "multipart/";

  private final MultipartLimits limits;

  public EncryptedMultipartFilter(
      @Value("${spring.servlet.multipart.max-file-size:1MB}") final DataSize maxFileSize,
      @Value("${spring.servlet.multipart.max-request-size:10MB}") final DataSize maxRequestSize,
      @Value("${server.tomcat.max-part-count:10}") final int maxPartCount,
      @Value("${server.tomcat.max-part-header-size:512B}") final DataSize maxPartHeaderSize,
      @Value("${server.tomcat.max-http-form-post-size:2MB}") final DataSize maxFormPostSize) {
    this.limits =
        new MultipartLimits(
            maxFileSize.toBytes(),
            maxRequestSize.toBytes(),
            maxPartCount,
            Math.toIntExact(maxPartHeaderSize.toBytes()),
            maxFormPostSize.toBytes());
  }

  @Override
  protected void doFilterInternal(
      final HttpServletRequest request,
      final HttpServletResponse response,
      final FilterChain filterChain)
      throws ServletException, IOException {

    if (!isMultipart(request)) {
      filterChain.doFilter(request, response);
      return;
    }

    try (final var multipart = new EncryptedMultipartRequest(request, this.limits)) {
      filterChain.doFilter(multipart, response);
    }
  }

  /**
   * Whether the container would parse parts of the request: a {@code multipart/} content type, as
   * Spring's {@code StandardServletMultipartResolver} decides too. A request that is already parsed
   * (a {@code MockMvc} one) is left as it is.
   */
  private static boolean isMultipart(final HttpServletRequest request) {
    return StringUtils.startsWithIgnoreCase(request.getContentType(), MULTIPART)
        && !(request instanceof MultipartHttpServletRequest);
  }
}
