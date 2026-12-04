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
package io.repsy.os.server.security.scan.sbom.dtos;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A write to a repo that may have pushed an SBOM (RPS-2816).
 *
 * @param relativePath the path of the request within the repo
 * @param artifactName the artifact the write pushed, when the protocol names one
 * @param artifactVersion the version the write pushed, when the protocol names one
 * @param storagePath the stored file of the pushed version, when the protocol names one
 */
public record PublishedSbomUpload(
    UUID repoId,
    String repoType,
    String repoName,
    String relativePath,
    @Nullable String artifactName,
    @Nullable String artifactVersion,
    @Nullable String storagePath) {}
