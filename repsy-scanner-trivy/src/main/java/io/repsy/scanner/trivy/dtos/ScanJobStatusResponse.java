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
import io.repsy.libs.scanner.dtos.ScanOutcome;
import io.repsy.libs.scanner.trivy.ScanJobStatus;
import org.jspecify.annotations.Nullable;

public record ScanJobStatusResponse(
    String scanId,
    ScanJobStatus status,
    @Nullable ScanOutcome result,
    @Nullable String errorMessage,
    @Nullable SbomInfo sbom,
    @Nullable String sbomError) {

  public static ScanJobStatusResponse from(final ScanJob job) {
    final var sbomOutcome = job.sbom();

    return new ScanJobStatusResponse(
        job.scanId(),
        job.status(),
        job.result(),
        job.errorMessage(),
        sbomOutcome == null ? null : sbomOutcome.info(),
        sbomOutcome == null ? null : sbomOutcome.error());
  }
}
