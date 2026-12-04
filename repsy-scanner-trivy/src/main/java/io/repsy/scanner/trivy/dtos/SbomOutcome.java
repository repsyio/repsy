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
package io.repsy.scanner.trivy.dtos;

import io.repsy.libs.scanner.dtos.SbomInfo;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/**
 * The SBOM of a completed scan: the file the scanner keeps until the job expires and its
 * description, or why there is none.
 */
public record SbomOutcome(@Nullable Path path, @Nullable SbomInfo info, @Nullable String error) {

  public static SbomOutcome of(final Path path, final SbomInfo info) {
    return new SbomOutcome(path, info, null);
  }

  public static SbomOutcome failed(final String error) {
    return new SbomOutcome(null, null, error);
  }
}
