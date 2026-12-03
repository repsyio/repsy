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
package io.repsy.os.server.protocols.docker.shared.cleanup.dtos;

import io.repsy.os.shared.repo.dtos.RepoInfo;
import java.util.List;

/**
 * One due cleanup policy, taken for a run (RPS-2808): the repo, whether a manager asked for the
 * run, and the tags the rules delete (none is still a run, recorded as such).
 */
public record CleanupRunPlan(RepoInfo repoInfo, boolean manual, List<TagDeletionInfo> deletions) {}
