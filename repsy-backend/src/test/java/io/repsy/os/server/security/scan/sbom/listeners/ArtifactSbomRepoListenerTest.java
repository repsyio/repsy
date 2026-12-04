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
package io.repsy.os.server.security.scan.sbom.listeners;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.repsy.os.server.security.scan.sbom.services.ArtifactSbomService;
import io.repsy.os.shared.repo.events.RepoDeletedEvent;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("ArtifactSbomRepoListener")
class ArtifactSbomRepoListenerTest {

  private static final UUID REPO_ID = UUID.randomUUID();
  private static final RepoDeletedEvent EVENT = new RepoDeletedEvent(REPO_ID, "NPM");

  private final ArtifactSbomService sbomService = mock(ArtifactSbomService.class);
  private final ArtifactSbomRepoListener listener = new ArtifactSbomRepoListener(this.sbomService);

  @Test
  @DisplayName("a deleted repo takes its SBOM files")
  void deletesTheFilesOfTheRepo() {
    this.listener.onRepoDeleted(EVENT);

    verify(this.sbomService).deleteRepo("NPM", REPO_ID);
  }

  @Test
  @DisplayName("a failure to take the files does not fail the repo delete")
  void failureDoesNotFailTheDelete() {
    doThrow(new IllegalStateException("storage down"))
        .when(this.sbomService)
        .deleteRepo("NPM", REPO_ID);

    assertThatCode(() -> this.listener.onRepoDeleted(EVENT)).doesNotThrowAnyException();
  }
}
