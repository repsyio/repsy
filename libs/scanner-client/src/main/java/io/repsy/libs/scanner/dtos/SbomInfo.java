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
package io.repsy.libs.scanner.dtos;

/**
 * The SBOM a completed scan produced, as {@code GET /scan/{scanId}} describes it: the document
 * itself is fetched with {@code GET /scan/{scanId}/sbom} while the scanner keeps the job
 * (RPS-2813).
 *
 * @param format the SBOM format, {@code cyclonedx}
 * @param specVersion the version of the format's specification, such as {@code 1.6}
 * @param componentCount the number of top-level components the document lists
 * @param sizeBytes the size of the document in bytes
 * @param sha256 the lower-case hex SHA-256 of the document
 */
public record SbomInfo(
    String format, String specVersion, int componentCount, long sizeBytes, String sha256) {

  public static final String CYCLONEDX = "cyclonedx";
}
