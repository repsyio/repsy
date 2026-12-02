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

import java.time.Instant;

/**
 * One timestamped build of a {@code SNAPSHOT} version, as its files in the version directory show
 * it (RPS-2801).
 *
 * @param buildVersion the timestamped version, {@code 1.0-20261201.101010-7}
 * @param size the bytes of every file of the build
 * @param uploadedAt the deploy time the build is stamped with
 */
public record SnapshotBuildItem(String buildVersion, long size, Instant uploadedAt) {}
