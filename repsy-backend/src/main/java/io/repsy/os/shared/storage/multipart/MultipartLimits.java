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

/**
 * The limits the servlet container puts on a multipart request, applied the same way by {@link
 * EncryptedMultipartParser}. A negative value means no limit.
 *
 * @param maxFileSize The largest part ({@code spring.servlet.multipart.max-file-size})
 * @param maxRequestSize The largest request ({@code spring.servlet.multipart.max-request-size})
 * @param maxPartCount The most parts in one request ({@code server.tomcat.max-part-count})
 * @param maxPartHeaderSize The largest header block of a part ({@code
 *     server.tomcat.max-part-header-size})
 * @param maxFormFieldsSize The most bytes all the parts without a file name may have together,
 *     which are held in memory ({@code server.tomcat.max-http-form-post-size})
 */
public record MultipartLimits(
    long maxFileSize,
    long maxRequestSize,
    int maxPartCount,
    int maxPartHeaderSize,
    long maxFormFieldsSize) {}
