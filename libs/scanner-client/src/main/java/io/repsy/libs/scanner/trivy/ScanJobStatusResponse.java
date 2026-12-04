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
package io.repsy.libs.scanner.trivy;

import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.libs.scanner.dtos.ScanOutcome;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The body of {@code GET /scan/{scanId}}.
 *
 * @param sbom the SBOM of a COMPLETED scan, or null when none was made (an older scanner, or {@code
 *     sbomError} says why)
 * @param sbomError why a COMPLETED scan has no SBOM ({@code sbomTooLarge}, {@code sbomFailed}),
 *     else null
 */
public record ScanJobStatusResponse(
    UUID scanId,
    ScanJobStatus status,
    @Nullable ScanOutcome result,
    @Nullable String errorMessage,
    @Nullable SbomInfo sbom,
    @Nullable String sbomError) {

  public static final String SBOM_TOO_LARGE = "sbomTooLarge";
  public static final String SBOM_FAILED = "sbomFailed";
}
