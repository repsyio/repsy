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
package io.repsy.os.server.protocols.shared.retention.dtos;

import org.jspecify.annotations.Nullable;

/** The rules of a retention policy, saved or only previewed. */
public record RetentionCriteria(
    String packageRegex,
    @Nullable String keepVersionRegex,
    int keepLastN,
    int keepDays,
    boolean prereleaseOnly) {}
