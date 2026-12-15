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
package io.repsy.os.shared.team.dtos;

import java.time.Instant;

/**
 * A team's grant on a repository as the repository list reads it (RPS-2877).
 *
 * @param repoName the repository
 * @param canWrite whether the grant writes
 * @param canManage whether the grant manages
 * @param createdAt when the grant was made
 */
public record TeamRepoListItem(
    String repoName, boolean canWrite, boolean canManage, Instant createdAt) {}
