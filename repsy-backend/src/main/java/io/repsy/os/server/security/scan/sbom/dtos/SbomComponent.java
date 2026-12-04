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

import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One component of a stored SBOM.
 *
 * @param name the name with its group in front ({@code group:name}, {@code @scope/name})
 * @param packageNames the names a scanner finding may give the component's package
 * @param licenses the licence ids, names or expressions
 */
public record SbomComponent(
    String name,
    Set<String> packageNames,
    @Nullable String version,
    @Nullable String purl,
    @Nullable String type,
    List<String> licenses) {}
