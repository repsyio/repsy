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
package io.repsy.os.server.protocols.maven.shared.artifact.dtos;

import io.repsy.protocols.maven.shared.artifact.dtos.ArtifactVersionType;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A version row as the retention policy sees it (RPS-2801): its coordinates, its type, when it was
 * registered and the release the artifact's metadata names, read for a whole repo in one query.
 *
 * @param createdAt the time the version was registered, its last update when that is not stored
 * @param release the artifact's {@code <release>}, null when it has no release
 */
public record ArtifactVersionRetentionItem(
    String groupName,
    String artifactName,
    String versionName,
    ArtifactVersionType type,
    @Nullable Instant createdAt,
    @Nullable String release) {}
